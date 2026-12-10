"""
Exact Python mirror of Kotlin's ScamTextNormalizer (ScamTaxonomy.kt) so TinyBERT
training, ONNX evaluation, and on-device Android inference share zero train/serve skew.
"""

from __future__ import annotations

import re
import unicodedata

USSD_REGEX = re.compile(r"\*\d{2,4}(?:\*[0-9*]+)*#")
AMOUNT_REGEX = re.compile(
    r"\b(?:ghs|ghc|gh¢|gh₵|cedis?)\s*\d{1,3}(?:,\d{3})*(?:\.\d{1,2})?\b|"
    r"\b(?:ghs|ghc|gh¢|gh₵|cedis?)\s*\d+(?:[.,]\d{1,2})?\b|"
    r"\b\d{1,3}(?:,\d{3})*(?:\.\d{1,2})?\s*(?:ghs|ghc|gh¢|gh₵|cedis?)\b|"
    r"\b\d+(?:[.,]\d{1,2})?\s*(?:ghs|ghc|gh¢|gh₵|cedis?)\b|"
    r"₵\s*\d{1,3}(?:,\d{3})*(?:\.\d{1,2})?|₵\s*\d+(?:[.,]\d{1,2})?",
    re.IGNORECASE,
)
PHONE_REGEX = re.compile(
    r"(?<!\w)(?:\+?233[\s-]?\d{2}[\s-]?\d{3}[\s-]?\d{4}|0\d{2}[\s-]?\d{3}[\s-]?\d{4})(?!\w)"
)
MULTI_SPACE_REGEX = re.compile(r"\s+")


def normalize_canonical(raw: str) -> str:
    """Replaces USSD codes, GHS/GHC amounts, and Ghanaian phone numbers with canonical tokens."""
    step1 = USSD_REGEX.sub(" [USSD] ", raw)
    step2 = AMOUNT_REGEX.sub(" [AMOUNT] ", step1)
    step3 = PHONE_REGEX.sub(" [PHONE] ", step2)
    return MULTI_SPACE_REGEX.sub(" ", step3).strip()


def normalize_for_tokenizer(raw: str) -> str:
    """
    Matches Kotlin ScamTextNormalizer.normalizeForTokenizer():
    uses lowercase vocabulary words ('amount', 'phone', 'ussd') so bert-base-uncased
    WordPiece never maps canonical placeholders to [UNK].
    """
    return (
        normalize_canonical(raw)
        .replace("[AMOUNT]", "amount")
        .replace("[PHONE]", "phone")
        .replace("[USSD]", "ussd")
        .lower()
    )


def strip_accents_like_android(text: str) -> str:
    """Mirrors Kotlin BertWordPieceTokenizer.stripAccents (NFD + drop Mn combining marks)."""
    decomposed = unicodedata.normalize("NFD", text)
    return "".join(ch for ch in decomposed if unicodedata.category(ch) != "Mn")


def dedup_key(raw: str) -> str:
    """
    Leakage-safe deduplication key: collapses whitespace, case, and variable numbers/amounts
    so near-identical copies of the same SMS template cannot leak across train and test splits.
    """
    norm = strip_accents_like_android(normalize_for_tokenizer(raw))
    # Collapse long transaction IDs (7+ digits) to 'txid' for template-level leakage detection.
    norm = re.sub(r"\b\d{7,}\b", "txid", norm)
    return MULTI_SPACE_REGEX.sub(" ", norm).strip()


def _is_punctuation(ch: str) -> bool:
    code = ord(ch)
    if (33 <= code <= 47) or (58 <= code <= 64) or (91 <= code <= 96) or (123 <= code <= 126):
        return True
    return unicodedata.category(ch).startswith("P")


class AndroidWordPieceTokenizer:
    """
    Bit-for-bit Python mirror of Android's BertWordPieceTokenizer (MomoGuardAnalyzer.kt).
    Avoids HuggingFace BertTokenizerFast(vocab_file=...) version quirks where vocab-only
    construction drops WordPiece / [CLS]-[SEP] post-processing.
    """

    PAD_ID = 0
    UNK_ID = 100
    CLS_ID = 101
    SEP_ID = 102

    def __init__(self, vocab_path: str, max_length: int = 128, lowercase: bool = True):
        self.max_length = max_length
        self.lowercase = lowercase
        self.vocab: dict[str, int] = {}
        with open(vocab_path, "r", encoding="utf-8") as f:
            for idx, line in enumerate(f):
                token = line.rstrip("\r\n")
                self.vocab[token] = idx

    def _basic_tokenize(self, text: str) -> list[str]:
        chars: list[str] = []
        for ch in text:
            cat = unicodedata.category(ch)
            if ch in ("\t", "\n", "\r"):
                chars.append(" ")
            elif cat in ("Cc", "Cf"):
                continue
            elif ch == " " or cat == "Zs":
                chars.append(" ")
            else:
                chars.append(ch)
        cleaned = "".join(chars)
        if self.lowercase:
            cleaned = strip_accents_like_android(cleaned.lower())

        tokens: list[str] = []
        for word in cleaned.strip().split():
            buf: list[str] = []
            for ch in word:
                if _is_punctuation(ch):
                    if buf:
                        tokens.append("".join(buf))
                        buf.clear()
                    tokens.append(ch)
                else:
                    buf.append(ch)
            if buf:
                tokens.append("".join(buf))
        return tokens

    def _wordpiece_ids(self, token: str) -> list[int]:
        if len(token) > 100:
            return [self.UNK_ID]
        pieces: list[int] = []
        start = 0
        n = len(token)
        while start < n:
            end = n
            found = None
            while start < end:
                sub = token[start:end] if start == 0 else f"##{token[start:end]}"
                if sub in self.vocab:
                    found = self.vocab[sub]
                    break
                end -= 1
            if found is None:
                return [self.UNK_ID]
            pieces.append(found)
            start = end
        return pieces

    def encode_one(self, text: str) -> tuple[list[int], list[int], list[int]]:
        ids = [self.CLS_ID]
        for tok in self._basic_tokenize(text):
            for pid in self._wordpiece_ids(tok):
                if len(ids) >= self.max_length - 1:
                    break
                ids.append(pid)
            if len(ids) >= self.max_length - 1:
                break
        ids.append(self.SEP_ID)

        real_len = len(ids)
        pad_len = self.max_length - real_len
        input_ids = ids + [self.PAD_ID] * pad_len
        attention_mask = [1] * real_len + [0] * pad_len
        token_type_ids = [0] * self.max_length
        return input_ids, attention_mask, token_type_ids

    def encode_batch(self, texts: list[str]):
        import numpy as np

        b_ids, b_mask, b_type = [], [], []
        for t in texts:
            i, m, tt = self.encode_one(t)
            b_ids.append(i)
            b_mask.append(m)
            b_type.append(tt)
        return {
            "input_ids": np.asarray(b_ids, dtype=np.int64),
            "attention_mask": np.asarray(b_mask, dtype=np.int64),
            "token_type_ids": np.asarray(b_type, dtype=np.int64),
        }
