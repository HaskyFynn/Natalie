"""
Fast post-training ONNX diagnostics & Transformer-safe INT8 requantization.
Uses AndroidWordPieceTokenizer (bit-for-bit mirror of MomoGuardAnalyzer.kt) so Python
evaluation matches Android inference identically.

Compares on held-out deduplicated test split (no retraining needed):
  1) FP32 ONNX (model_fp32.onnx)
  2) Compact QUInt8 (~14.5 MB, quant_pre_process + classifier excluded)
  3) Compact QInt8  (~14.5 MB, quant_pre_process + classifier excluded)
Picks the best compact INT8 candidate as ml/artifacts/model_int8.onnx.

Usage:
    python ml/requantize_and_verify.py
    python ml/requantize_and_verify.py --copy_to_android
"""

from __future__ import annotations

import argparse
import json
import shutil
import time
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import pandas as pd
from onnxruntime.quantization import QuantType, quantize_dynamic
from onnxruntime.quantization.shape_inference import quant_pre_process
from sklearn.metrics import f1_score, precision_score, recall_score, roc_auc_score

from text_normalizer import AndroidWordPieceTokenizer

MAX_LENGTH = 128


def eval_onnx(
    model_path: Path,
    tokenizer: AndroidWordPieceTokenizer,
    test_df: pd.DataFrame,
    threshold: float = 0.45,
) -> tuple[dict, float]:
    session = ort.InferenceSession(str(model_path), providers=["CPUExecutionProvider"])
    texts = test_df["clean_text"].tolist()
    y_true = test_df["label"].to_numpy()
    probs_all = []
    t0 = time.perf_counter()
    for i in range(0, len(texts), 64):
        enc = tokenizer.encode_batch(texts[i : i + 64])
        logits = session.run(None, enc)[0]
        shifted = logits - logits.max(axis=-1, keepdims=True)
        exps = np.exp(shifted)
        probs = (exps / exps.sum(axis=-1, keepdims=True))[:, 1]
        probs_all.append(probs)
    ms_per_msg = (time.perf_counter() - t0) * 1000.0 / max(len(texts), 1)

    probs = np.concatenate(probs_all)
    preds = (probs >= threshold).astype(int)

    def slice_metrics(mask: np.ndarray) -> dict:
        yt, yp, pr = y_true[mask], preds[mask], probs[mask]
        neg = int((yt == 0).sum())
        fp = int(((yt == 0) & (yp == 1)).sum())
        pos_probs = pr[yt == 1]
        neg_probs = pr[yt == 0]
        return {
            "rows": int(mask.sum()),
            "precision": round(float(precision_score(yt, yp, zero_division=0)), 4),
            "recall": round(float(recall_score(yt, yp, zero_division=0)), 4),
            "f1": round(float(f1_score(yt, yp, zero_division=0)), 4),
            "fpr": round(fp / neg, 4) if neg > 0 else 0.0,
            "roc_auc": round(float(roc_auc_score(yt, pr)), 4) if len(np.unique(yt)) == 2 else None,
            "fraud_prob_median": round(float(np.median(pos_probs)), 4) if len(pos_probs) else None,
            "legit_prob_median": round(float(np.median(neg_probs)), 4) if len(neg_probs) else None,
        }

    return (
        {
            "overall": slice_metrics(np.ones(len(test_df), dtype=bool)),
            "momo_specific": slice_metrics((test_df["tier"] == "momo_specific").to_numpy()),
            "general": slice_metrics((test_df["tier"] == "general").to_numpy()),
        },
        ms_per_msg,
    )


def find_classifier_nodes(onnx_path: Path) -> list[str]:
    model = onnx.load(str(onnx_path))
    excluded = []
    for node in model.graph.node:
        name_l = node.name.lower()
        outs_l = " ".join(o.lower() for o in node.output)
        if "classifier" in name_l or "logits" in outs_l:
            excluded.append(node.name)
    return excluded


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--artifacts_dir", default="ml/artifacts")
    parser.add_argument("--test_csv", default="ml/splits/test.csv")
    parser.add_argument("--vocab", default=None)
    parser.add_argument("--threshold", type=float, default=0.45)
    parser.add_argument("--copy_to_android", action="store_true")
    args = parser.parse_args()

    out_dir = Path(args.artifacts_dir)
    fp32_path = out_dir / "model_fp32.onnx"
    prep_path = out_dir / "model_fp32_prep.onnx"
    cand_quint8 = out_dir / "model_int8_quint8.onnx"
    cand_qint8 = out_dir / "model_int8_qint8.onnx"
    int8_path = out_dir / "model_int8.onnx"
    vocab_path = Path(args.vocab) if args.vocab else (out_dir / "vocab.txt")
    if not vocab_path.exists():
        vocab_path = Path("app/src/main/assets/vocab.txt")

    test_df = pd.read_csv(args.test_csv)
    tokenizer = AndroidWordPieceTokenizer(str(vocab_path), max_length=MAX_LENGTH, lowercase=True)
    sanity = tokenizer.encode_one("your mtn momo pin is blocked")[0][:10]
    print(f"Tokenizer sanity IDs (expect [101, ..., 102], no 100): {sanity}")

    print("\n1) Evaluating FP32 ONNX on held-out test split...")
    fp32_metrics, fp32_ms = eval_onnx(fp32_path, tokenizer, test_df, args.threshold)
    print(f"FP32 ({fp32_path.stat().st_size / 1e6:.2f} MB, {fp32_ms:.2f} ms/msg):")
    print(json.dumps(fp32_metrics, indent=2))

    print("\n2) Pre-processing & quantizing compact INT8 candidates (classifier kept FP32)...")
    quant_pre_process(str(fp32_path), str(prep_path), skip_symbolic_shape=False)
    excluded = find_classifier_nodes(prep_path)
    print(f"Excluding classifier nodes: {excluded}")

    quantize_dynamic(
        model_input=str(prep_path),
        model_output=str(cand_quint8),
        weight_type=QuantType.QUInt8,
        nodes_to_exclude=excluded,
    )
    quantize_dynamic(
        model_input=str(prep_path),
        model_output=str(cand_qint8),
        weight_type=QuantType.QInt8,
        nodes_to_exclude=excluded,
    )
    if prep_path.exists():
        prep_path.unlink()

    m_u8, ms_u8 = eval_onnx(cand_quint8, tokenizer, test_df, args.threshold)
    print(f"\n3a) Compact QUInt8 ({cand_quint8.stat().st_size / 1e6:.2f} MB, {ms_u8:.2f} ms/msg):")
    print(json.dumps(m_u8, indent=2))

    m_s8, ms_s8 = eval_onnx(cand_qint8, tokenizer, test_df, args.threshold)
    print(f"\n3b) Compact QInt8 ({cand_qint8.stat().st_size / 1e6:.2f} MB, {ms_s8:.2f} ms/msg):")
    print(json.dumps(m_s8, indent=2))

    # Pick whichever compact INT8 variant has higher overall F1 (tie-break on momo_specific F1).
    u8_score = (m_u8["overall"]["f1"], m_u8["momo_specific"]["f1"])
    s8_score = (m_s8["overall"]["f1"], m_s8["momo_specific"]["f1"])
    if u8_score >= s8_score:
        winner, winner_name, winner_metrics = cand_quint8, "QUInt8", m_u8
    else:
        winner, winner_name, winner_metrics = cand_qint8, "QInt8", m_s8

    shutil.copy2(winner, int8_path)
    cand_quint8.unlink(missing_ok=True)
    cand_qint8.unlink(missing_ok=True)
    (out_dir / "test_metrics.json").write_text(json.dumps(winner_metrics, indent=2), encoding="utf-8")
    print(f"\nSelected {winner_name} -> {int8_path} ({int8_path.stat().st_size / 1e6:.2f} MB)")

    if args.copy_to_android:
        assets_dir = Path("app/src/main/assets")
        shutil.copy2(int8_path, assets_dir / "model_int8.onnx")
        dest_vocab = assets_dir / "vocab.txt"
        if vocab_path.resolve() != dest_vocab.resolve():
            shutil.copy2(vocab_path, dest_vocab)
        print(f"Copied {int8_path.name} into {assets_dir}")


if __name__ == "__main__":
    main()
