"""
Evaluates the packaged Android TinyBERT ONNX INT8 model (app/src/main/assets/model_int8.onnx)
against guard_unified_dataset.csv using the exact tokenizer & normalization pipeline used on device.

Usage (from project root):
    python ml/evaluate_current_onnx.py
    python ml/evaluate_current_onnx.py --model ml/artifacts/model_int8.onnx
"""

from __future__ import annotations

import argparse
import time
from pathlib import Path

import numpy as np
import onnxruntime as ort
import pandas as pd
from sklearn.metrics import classification_report, f1_score, precision_score, recall_score, roc_auc_score

from text_normalizer import AndroidWordPieceTokenizer, dedup_key, normalize_for_tokenizer

MAX_LENGTH = 128
WATCH_THRESHOLD = 0.45
DANGER_THRESHOLD = 0.75


def softmax(logits: np.ndarray) -> np.ndarray:
    shifted = logits - np.max(logits, axis=-1, keepdims=True)
    exps = np.exp(shifted)
    return exps / np.sum(exps, axis=-1, keepdims=True)


def run_onnx_inference(
    session: ort.InferenceSession,
    tokenizer: AndroidWordPieceTokenizer,
    texts: list[str],
    batch_size: int = 64,
) -> tuple[np.ndarray, float]:
    probs_all: list[np.ndarray] = []
    input_names = {inp.name for inp in session.get_inputs()}

    t0 = time.perf_counter()
    for i in range(0, len(texts), batch_size):
        batch = texts[i : i + batch_size]
        enc = tokenizer.encode_batch(batch)
        feed = {
            "input_ids": enc["input_ids"],
            "attention_mask": enc["attention_mask"],
        }
        if "token_type_ids" in input_names:
            feed["token_type_ids"] = enc["token_type_ids"]
        logits = session.run(None, feed)[0]
        probs = softmax(logits)[:, 1]
        probs_all.append(probs)
    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    return np.concatenate(probs_all), elapsed_ms / max(len(texts), 1)


def summarize_slice(name: str, y_true: np.ndarray, probs: np.ndarray, threshold: float) -> str:
    preds = (probs >= threshold).astype(int)
    p = precision_score(y_true, preds, zero_division=0)
    r = recall_score(y_true, preds, zero_division=0)
    f1 = f1_score(y_true, preds, zero_division=0)
    neg = (y_true == 0).sum()
    fp = ((y_true == 0) & (preds == 1)).sum()
    fpr = (fp / neg) if neg > 0 else 0.0
    auc = roc_auc_score(y_true, probs) if len(np.unique(y_true)) == 2 else float("nan")
    auc_str = f"{auc:.4f}" if not np.isnan(auc) else "n/a"
    return f"{name:28s} | n={len(y_true):5d} | P={p*100:6.2f}% | R={r*100:6.2f}% | F1={f1*100:6.2f}% | FPR={fpr*100:5.2f}% | AUC={auc_str}"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dataset", default="guard_unified_dataset.csv")
    parser.add_argument("--model", default="app/src/main/assets/model_int8.onnx")
    parser.add_argument("--vocab", default="app/src/main/assets/vocab.txt")
    parser.add_argument("--threshold", type=float, default=WATCH_THRESHOLD)
    parser.add_argument("--dedup", action="store_true", help="Evaluate on deduplicated rows only")
    args = parser.parse_args()

    df = pd.read_csv(args.dataset)
    df = df.dropna(subset=["raw_text", "label"]).reset_index(drop=True)
    df["raw_text"] = df["raw_text"].astype(str)
    df["label"] = df["label"].astype(int)
    for col in ("tier", "source", "fraud_type"):
        if col in df.columns:
            df[col] = df[col].fillna("unknown").astype(str)
        else:
            df[col] = "unknown"

    if args.dedup:
        df["dedup_key"] = df["raw_text"].map(dedup_key)
        before = len(df)
        df = df.drop_duplicates(subset=["dedup_key"]).reset_index(drop=True)
        print(f"Deduplicated: {before} -> {len(df)} unique templates")

    tokenizer = AndroidWordPieceTokenizer(str(Path(args.vocab)), max_length=MAX_LENGTH, lowercase=True)
    sanity = tokenizer.encode_one("your mtn momo pin is blocked")[0][:10]
    print(f"Tokenizer sanity IDs (expect [101, ..., 102], no 100): {sanity}")
    session = ort.InferenceSession(str(Path(args.model)), providers=["CPUExecutionProvider"])

    cleaned_texts = [normalize_for_tokenizer(t) for t in df["raw_text"].tolist()]
    probs, ms_per_row = run_onnx_inference(session, tokenizer, cleaned_texts)
    y_true = df["label"].to_numpy()

    print(f"\nModel: {args.model}  (avg {ms_per_row:.2f} ms/msg on CPU, threshold={args.threshold})")
    print("-" * 100)
    print(summarize_slice("OVERALL", y_true, probs, args.threshold))
    for tier, grp in df.groupby("tier"):
        idx = grp.index.to_numpy()
        print(summarize_slice(f"tier:{tier}", y_true[idx], probs[idx], args.threshold))
    print("-" * 100)
    for src, grp in df.groupby("source"):
        idx = grp.index.to_numpy()
        print(summarize_slice(f"source:{src}", y_true[idx], probs[idx], args.threshold))
    print("-" * 100)
    for ft, grp in df.groupby("fraud_type"):
        idx = grp.index.to_numpy()
        print(summarize_slice(f"type:{ft}", y_true[idx], probs[idx], args.threshold))

    print("\nClassification report (overall):")
    print(classification_report(y_true, (probs >= args.threshold).astype(int), digits=4))


if __name__ == "__main__":
    main()
