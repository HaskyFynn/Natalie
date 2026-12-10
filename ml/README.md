# MoMoGuard 2.0 — TinyBERT Evaluation & Retraining Pipeline

Reproducible Python pipeline aligned byte-for-byte with Android's on-device preprocessing (`ScamTextNormalizer.normalizeForTokenizer`, `BertWordPieceTokenizer` lowercasing + accent stripping, `max_length = 128`).

## Setup (PowerShell, from project root)

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r ml\requirements.txt
```

## 1. Benchmark the Existing MoMoGuard 1.0 ONNX Model (Baseline)

```powershell
python ml\evaluate_current_onnx.py
python ml\evaluate_current_onnx.py --dedup
```

## 2. Clean, Deduplicate, Retrain TinyBERT & Export INT8 ONNX

- Deduplicates repeated SMS templates before splitting so held-out test metrics are leakage-free (`ml/splits/{train,val,test}.csv`).
- Upweights `momo_specific` Ghanaian messages (`--momo_boost 2.0`).
- Exports `ml/artifacts/model_int8.onnx`, `vocab.txt`, and `test_metrics.json`.

```powershell
python ml\train_tinybert_momoguard.py --epochs 4 --batch_size 32
```

When the held-out `momo_specific` and `general` metrics beat the 1.0 baseline, deploy directly into Android assets:

```powershell
python ml\train_tinybert_momoguard.py --epochs 4 --batch_size 32 --copy_to_android
```
