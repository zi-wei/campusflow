import hashlib
import re
import unicodedata


def canonical_text(value: str) -> str:
    text = unicodedata.normalize("NFKC", value).strip()
    text = text.replace("\uff1a", ":")
    return re.sub(r"\s+", " ", text)


def event_fingerprint(value: str) -> bytes:
    return hashlib.sha256(canonical_text(value).encode("utf-8")).digest()
