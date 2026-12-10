"""
Exact Python mirror of Kotlin's ScamTextNormalizer (ScamTaxonomy.kt) so TinyBERT
training, ONNX evaluation, and on-device Android inference share zero train/serve skew.
"""

from __future__ import annotations

import re
import unicodedata

USSD_REGEX = re.compile(r"\*\d{2,4}(?:\*[0-9*]+)*#")
AMOUNT_REGEX = re.compile(
    r"(?i)\b(?:ghs|ghc|gh¢|gh₵|cedis?)\s*\d{1,3}(?:,\d{3})*(?:\.\d{1,2})?\b|"
    r"(?i)\b(?:ghs|ghc|gh¢|gh₵|cedis?)\s*\d+(?:[.,]\d{1,2})?\b|"
    r"(?i)\b\d{1,3}(?:,\d{3})*(?:\.\d{1,2})?\s*(?:ghs|ghc|gh¢|gh₵|cedis?)\b|"
    r"(?i)\b\d+(?:[.,]\d{1,2})?\s*(?:ghs|ghc|gh¢|gh₵|cedis?)\b|"
    r"₵\s*\d{1,3}(?:,\d{3})*(?:\.\d{1,2})?|₵\s*\d+(?:[.,]\d{1,2})?"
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
