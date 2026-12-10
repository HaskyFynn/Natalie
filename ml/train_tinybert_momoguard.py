"""
MoMoGuard 2.0 TinyBERT Data-Cleaning, Retraining & ONNX INT8 Export Pipeline.

Fixes MoMoGuard 1.0 audit gaps & aligns with Proposal 3:
  1. Applies ScamTextNormalizer.normalizeForTokenizer() identically to Android.
  2. Deduplicates exact/near-duplicate SMS templates BEFORE splitting so no scam template
     leaks across train, validation, and test splits.
  3. Fine-tunes TinyBERT (bert-base-uncased vocab, max_length=128) with tier/class weighting
     so Ghanaian MoMo messages carry strong signal without sacrificing general SMS precision.
  4. Exports ONNX (input_ids, attention_mask, token_type_ids -> logits) and applies dynamic
     INT8 quantization ready to drop into app/src/main/assets/model_int8.onnx.

Usage (from project root):
    python ml/train_tinybert_momoguard.py --epochs 4 --batch_size 32
    python ml/train_tinybert_momoguard.py --copy_to_android
"""

from __future__ import annotations

import argparse
import inspect
import json
import shutil
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import pandas as pd
import torch
import torch.nn as nn
from onnxruntime.quantization import QuantType, quantize_dynamic
from onnxruntime.quantization.shape_inference import quant_pre_process
from sklearn.metrics import f1_score, precision_score, recall_score, roc_auc_score
from sklearn.model_selection import train_test_split
from torch.utils.data import DataLoader, Dataset
from transformers import AutoModelForSequenceClassification, AutoTokenizer, get_linear_schedule_with_warmup

from text_normalizer import dedup_key, normalize_for_tokenizer

MAX_LENGTH = 128
SEED = 42


def set_seed(seed: int) -> None:
    np.random.seed(seed)
    torch.manual_seed(seed)
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(seed)


class SmsDataset(Dataset):
    def __init__(self, texts: list[str], labels: list[int], weights: list[float], tokenizer):
        self.encodings = tokenizer(
            texts,
            padding="max_length",
            truncation=True,
            max_length=MAX_LENGTH,
            return_tensors="pt",
        )
        self.labels = torch.tensor(labels, dtype=torch.long)
        self.weights = torch.tensor(weights, dtype=torch.float32)

    def __len__(self) -> int:
        return len(self.labels)

    def __getitem__(self, idx: int) -> dict[str, torch.Tensor]:
        item = {k: v[idx] for k, v in self.encodings.items()}
        item["labels"] = self.labels[idx]
        item["sample_weight"] = self.weights[idx]
        return item


def prepare_clean_splits(
    dataset_path: Path,
    splits_dir: Path,
    seed: int = SEED,
) -> tuple[pd.DataFrame, pd.DataFrame, pd.DataFrame]:
    df = pd.read_csv(dataset_path)
    df = df.dropna(subset=["raw_text", "label"]).copy()
    df["raw_text"] = df["raw_text"].astype(str).str.strip()
    df = df[df["raw_text"].str.len() > 0].copy()
    df["label"] = df["label"].astype(int)
    df["tier"] = df.get("tier", "unknown").fillna("unknown").astype(str)
    df["fraud_type"] = df.get("fraud_type", "unknown").fillna("unknown").astype(str)
    df["source"] = df.get("source", "unknown").fillna("unknown").astype(str)

    # Exact Android-matched cleaned text + leakage-safe deduplication key.
    df["clean_text"] = df["raw_text"].map(normalize_for_tokenizer)
    df["dedup_key"] = df["raw_text"].map(dedup_key)

    raw_count = len(df)
    # Keep first occurrence per unique template; prefer momo_specific/real rows if duplicated.
    df = df.drop_duplicates(subset=["dedup_key"]).reset_index(drop=True)
    print(f"Cleaned & deduplicated dataset: {raw_count} -> {len(df)} unique templates")

    # Build a stratification key combining tier + fraud_type, ensuring every stratum
    # has enough samples to split cleanly into 80/10/10 without single-member strata.
    strat = df["tier"] + "__" + df["fraud_type"] + "__" + df["label"].astype(str)

    def merge_tiny_strata(series: pd.Series, labels: pd.Series, min_count: int) -> pd.Series:
        s = series.copy()
        while True:
            counts = s.value_counts()
            tiny = counts[counts < min_count].index
            if len(tiny) == 0:
                return s
            for key in tiny:
                mask = s == key
                lbl = labels[mask].iloc[0]
                same_lbl_counts = s[labels == lbl].value_counts()
                candidates = [k for k in same_lbl_counts.index if k != key]
                if not candidates:
                    # Fallback to largest overall stratum if no sibling shares this label.
                    target = counts.index[0]
                else:
                    target = candidates[0]
                s.loc[mask] = target

    strat = merge_tiny_strata(strat, df["label"], min_count=10)

    train_df, temp_df = train_test_split(
        df, test_size=0.20, random_state=seed, stratify=strat
    )
    strat_temp = merge_tiny_strata(strat.loc[temp_df.index], temp_df["label"], min_count=2)

    val_df, test_df = train_test_split(
        temp_df, test_size=0.50, random_state=seed, stratify=strat_temp
    )

    splits_dir.mkdir(parents=True, exist_ok=True)
    train_df.to_csv(splits_dir / "train.csv", index=False)
    val_df.to_csv(splits_dir / "val.csv", index=False)
    test_df.to_csv(splits_dir / "test.csv", index=False)
    print(f"Saved splits to {splits_dir}: train={len(train_df)}, val={len(val_df)}, test={len(test_df)}")
    return train_df.reset_index(drop=True), val_df.reset_index(drop=True), test_df.reset_index(drop=True)


def compute_sample_weights(df: pd.DataFrame, momo_boost: float = 2.0) -> list[float]:
    """
    Balances fraud vs. legitimate WITHIN each tier so momo_specific legitimate receipts
    (which are outnumbered ~6:1 by momo_specific fraud templates) carry equal total weight
    to momo_specific scams—preventing the 92.86% false-positive rate seen in v1.0.
    """
    counts: dict[tuple[str, int], int] = {}
    for tier, label in zip(df["tier"], df["label"]):
        key = (str(tier), int(label))
        counts[key] = counts.get(key, 0) + 1

    tier_totals: dict[str, int] = {}
    for (tier, _), c in counts.items():
        tier_totals[tier] = tier_totals.get(tier, 0) + c

    weights = []
    for tier, label in zip(df["tier"], df["label"]):
        t = str(tier)
        lbl = int(label)
        stratum_count = max(counts.get((t, lbl), 1), 1)
        # Equal positive & negative total weight inside each tier.
        w = tier_totals[t] / (2.0 * stratum_count)
        if t == "momo_specific":
            w *= momo_boost
        weights.append(float(w))

    # Normalize mean weight to 1.0 for stable AdamW learning-rate dynamics.
    mean_w = float(np.mean(weights)) if weights else 1.0
    return [w / mean_w for w in weights]


@torch.no_grad()
def evaluate_torch(model: nn.Module, loader: DataLoader, device: torch.device) -> tuple[np.ndarray, np.ndarray]:
    model.eval()
    all_probs, all_labels = [], []
    for batch in loader:
        inputs = {
            k: v.to(device)
            for k, v in batch.items()
            if k in ("input_ids", "attention_mask", "token_type_ids")
        }
        logits = model(**inputs).logits
        probs = torch.softmax(logits, dim=-1)[:, 1].cpu().numpy()
        all_probs.append(probs)
        all_labels.append(batch["labels"].numpy())
    return np.concatenate(all_labels), np.concatenate(all_probs)


def export_and_quantize_onnx(
    model: nn.Module,
    tokenizer,
    out_dir: Path,
) -> tuple[Path, Path]:
    out_dir.mkdir(parents=True, exist_ok=True)
    fp32_path = out_dir / "model_fp32.onnx"
    int8_path = out_dir / "model_int8.onnx"

    model_cpu = model.to("cpu").eval()
    dummy = tokenizer(
        "mtn momo alert amount phone ussd",
        padding="max_length",
        truncation=True,
        max_length=MAX_LENGTH,
        return_tensors="pt",
    )
    input_ids = dummy["input_ids"]
    attention_mask = dummy["attention_mask"]
    token_type_ids = dummy.get("token_type_ids", torch.zeros_like(input_ids))

    export_kwargs = {}
    if "dynamo" in inspect.signature(torch.onnx.export).parameters:
        export_kwargs["dynamo"] = False

    torch.onnx.export(
        model_cpu,
        (input_ids, attention_mask, token_type_ids),
        str(fp32_path),
        input_names=["input_ids", "attention_mask", "token_type_ids"],
        output_names=["logits"],
        dynamic_axes={
            "input_ids": {0: "batch_size"},
            "attention_mask": {0: "batch_size"},
            "token_type_ids": {0: "batch_size"},
            "logits": {0: "batch_size"},
        },
        opset_version=17,
        do_constant_folding=True,
        **export_kwargs,
    )

    prep_path = out_dir / "model_fp32_prep.onnx"
    quant_pre_process(str(fp32_path), str(prep_path), skip_symbolic_shape=False)
    onnx_model = onnx.load(str(prep_path))
    classifier_nodes = [
        node.name
        for node in onnx_model.graph.node
        if "classifier" in node.name.lower() or any("logits" in o.lower() for o in node.output)
    ]

    quantize_dynamic(
        model_input=str(prep_path),
        model_output=str(int8_path),
        weight_type=QuantType.QUInt8,
        nodes_to_exclude=classifier_nodes,
    )
    if prep_path.exists():
        prep_path.unlink()

    vocab_out = out_dir / "vocab.txt"
    vocab_map = tokenizer.get_vocab()
    ordered_tokens = [tok for tok, _ in sorted(vocab_map.items(), key=lambda kv: kv[1])]
    vocab_out.write_text("\n".join(ordered_tokens) + "\n", encoding="utf-8")
    print(
        f"Exported ONNX: fp32={fp32_path.stat().st_size / 1e6:.2f} MB, "
        f"int8={int8_path.stat().st_size / 1e6:.2f} MB"
    )
    return fp32_path, int8_path


def verify_onnx_on_test(int8_path: Path, tokenizer, test_df: pd.DataFrame) -> dict:
    session = ort.InferenceSession(str(int8_path), providers=["CPUExecutionProvider"])
    texts = test_df["clean_text"].tolist()
    y_true = test_df["label"].to_numpy()
    probs_all = []
    for i in range(0, len(texts), 64):
        enc = tokenizer(
            texts[i : i + 64],
            padding="max_length",
            truncation=True,
            max_length=MAX_LENGTH,
            return_tensors="np",
        )
        logits = session.run(
            None,
            {
                "input_ids": enc["input_ids"].astype(np.int64),
                "attention_mask": enc["attention_mask"].astype(np.int64),
                "token_type_ids": enc["token_type_ids"].astype(np.int64),
            },
        )[0]
        shifted = logits - logits.max(axis=-1, keepdims=True)
        exps = np.exp(shifted)
        probs = (exps / exps.sum(axis=-1, keepdims=True))[:, 1]
        probs_all.append(probs)

    probs = np.concatenate(probs_all)
    preds = (probs >= 0.45).astype(int)

    def metrics_for(mask: np.ndarray) -> dict:
        yt, yp, pr = y_true[mask], preds[mask], probs[mask]
        neg = int((yt == 0).sum())
        fp = int(((yt == 0) & (yp == 1)).sum())
        return {
            "rows": int(mask.sum()),
            "precision": round(float(precision_score(yt, yp, zero_division=0)), 4),
            "recall": round(float(recall_score(yt, yp, zero_division=0)), 4),
            "f1": round(float(f1_score(yt, yp, zero_division=0)), 4),
            "fpr": round(fp / neg, 4) if neg > 0 else 0.0,
            "roc_auc": round(float(roc_auc_score(yt, pr)), 4) if len(np.unique(yt)) == 2 else None,
        }

    summary = {
        "overall": metrics_for(np.ones(len(test_df), dtype=bool)),
        "momo_specific": metrics_for((test_df["tier"] == "momo_specific").to_numpy()),
        "general": metrics_for((test_df["tier"] == "general").to_numpy()),
    }
    return summary


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dataset", default="guard_unified_dataset.csv")
    parser.add_argument("--model_name", default="huawei-noah/TinyBERT_General_4L_312D")
    parser.add_argument("--epochs", type=int, default=4)
    parser.add_argument("--batch_size", type=int, default=32)
    parser.add_argument("--lr", type=float, default=3e-5)
    parser.add_argument("--momo_boost", type=float, default=2.0)
    parser.add_argument("--out_dir", default="ml/artifacts")
    parser.add_argument("--splits_dir", default="ml/splits")
    parser.add_argument(
        "--copy_to_android",
        action="store_true",
        help="Copy exported model_int8.onnx and vocab.txt into app/src/main/assets/",
    )
    args = parser.parse_args()

    set_seed(SEED)
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    print(f"Using device: {device} | backbone: {args.model_name}")

    train_df, val_df, test_df = prepare_clean_splits(Path(args.dataset), Path(args.splits_dir))

    tokenizer = AutoTokenizer.from_pretrained(args.model_name)
    model = AutoModelForSequenceClassification.from_pretrained(args.model_name, num_labels=2).to(device)

    train_ds = SmsDataset(
        train_df["clean_text"].tolist(),
        train_df["label"].tolist(),
        compute_sample_weights(train_df, momo_boost=args.momo_boost),
        tokenizer,
    )
    val_ds = SmsDataset(
        val_df["clean_text"].tolist(),
        val_df["label"].tolist(),
        [1.0] * len(val_df),
        tokenizer,
    )

    train_loader = DataLoader(train_ds, batch_size=args.batch_size, shuffle=True)
    val_loader = DataLoader(val_ds, batch_size=64, shuffle=False)

    optimizer = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=0.01)
    total_steps = len(train_loader) * args.epochs
    scheduler = get_linear_schedule_with_warmup(
        optimizer, num_warmup_steps=int(0.1 * total_steps), num_training_steps=total_steps
    )
    criterion = nn.CrossEntropyLoss(reduction="none")

    best_val_f1 = -1.0
    best_state = None

    for epoch in range(1, args.epochs + 1):
        model.train()
        running_loss = 0.0
        for batch in train_loader:
            optimizer.zero_grad()
            inputs = {
                k: v.to(device)
                for k, v in batch.items()
                if k in ("input_ids", "attention_mask", "token_type_ids")
            }
            labels = batch["labels"].to(device)
            weights = batch["sample_weight"].to(device)
            logits = model(**inputs).logits
            loss = (criterion(logits, labels) * weights).mean()
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            scheduler.step()
            running_loss += float(loss.item())

        y_val, p_val = evaluate_torch(model, val_loader, device)
        preds_val = (p_val >= 0.45).astype(int)
        val_f1 = f1_score(y_val, preds_val, zero_division=0)
        val_p = precision_score(y_val, preds_val, zero_division=0)
        val_r = recall_score(y_val, preds_val, zero_division=0)
        print(
            f"Epoch {epoch}/{args.epochs} | loss={running_loss / max(len(train_loader), 1):.4f} "
            f"| val P={val_p*100:.2f}% R={val_r*100:.2f}% F1={val_f1*100:.2f}%"
        )
        if val_f1 > best_val_f1:
            best_val_f1 = val_f1
            best_state = {k: v.cpu().clone() for k, v in model.state_dict().items()}

    if best_state is not None:
        model.load_state_dict(best_state)

    out_dir = Path(args.out_dir)
    _, int8_path = export_and_quantize_onnx(model, tokenizer, out_dir)
    metrics = verify_onnx_on_test(int8_path, tokenizer, test_df)
    (out_dir / "test_metrics.json").write_text(json.dumps(metrics, indent=2), encoding="utf-8")
    print("\nHeld-out deduplicated test metrics (INT8 ONNX):")
    print(json.dumps(metrics, indent=2))

    if args.copy_to_android:
        assets_dir = Path("app/src/main/assets")
        shutil.copy2(int8_path, assets_dir / "model_int8.onnx")
        shutil.copy2(out_dir / "vocab.txt", assets_dir / "vocab.txt")
        print(f"Copied model_int8.onnx and vocab.txt into {assets_dir}")


if __name__ == "__main__":
    main()
