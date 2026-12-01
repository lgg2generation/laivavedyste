"""Per-device bearer tokens (stdlib only, NFR-03).

The server keeps only SHA-256 hashes of device tokens (`API_TOKENS` =
`device:sha256hex,...`), so a leaked `.env` does not leak usable tokens.
"""

import hashlib
import hmac
import re
from collections.abc import Mapping

DEVICE_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$")
_HASH_RE = re.compile(r"^[0-9a-f]{64}$")


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def parse_tokens(raw: str) -> dict[str, str]:
    """Parse `device:sha256hex,...` into {device: hash}.

    Raises ValueError for malformed input; the message never contains the value.
    """
    tokens: dict[str, str] = {}
    for position, entry in enumerate(raw.split(","), start=1):
        entry = entry.strip()
        if not entry:
            continue
        device, sep, digest = entry.partition(":")
        device, digest = device.strip(), digest.strip().lower()
        if not sep or not DEVICE_RE.match(device):
            raise ValueError(f"entry {position} is not 'device:sha256hex'")
        if not _HASH_RE.match(digest):
            raise ValueError(f"entry {position} does not hold a 64-character hex SHA-256 hash")
        if device in tokens:
            raise ValueError(f"entry {position} repeats a device name")
        tokens[device] = digest
    if not tokens:
        raise ValueError("no token entries")
    return tokens


def verify_token(presented: str | None, tokens: Mapping[str, str]) -> str | None:
    """Return the device whose hash matches `presented`, else None.

    Compares against every configured hash with `hmac.compare_digest` and never
    stops early, so timing does not reveal which entry (if any) matched.
    """
    if not presented:
        return None
    digest = hash_token(presented).encode("ascii")
    matched: str | None = None
    for device, expected in tokens.items():
        if hmac.compare_digest(digest, expected.encode("ascii")) and matched is None:
            matched = device
    return matched
