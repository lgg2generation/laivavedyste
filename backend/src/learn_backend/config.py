"""Settings from environment variables (stdlib only).

The backend refuses to start without a database URL and at least one device
token hash, so it can never run open (NFR-03). Error messages name the
variable but never echo its value (SEC-02).
"""

import re
from collections.abc import Mapping
from dataclasses import dataclass, field

_DEVICE_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$")
_HASH_RE = re.compile(r"^[0-9a-f]{64}$")


class ConfigError(Exception):
    """Configuration is missing or malformed. The message never holds a secret value."""


@dataclass(frozen=True)
class Settings:
    database_url: str = field(repr=False)
    api_tokens: Mapping[str, str] = field(repr=False)


def parse_api_tokens(raw: str) -> dict[str, str]:
    """Parse `device:sha256hex,...` into {device: hash}. Raises ValueError without the value."""
    tokens: dict[str, str] = {}
    for position, entry in enumerate(raw.split(","), start=1):
        entry = entry.strip()
        if not entry:
            continue
        device, sep, digest = entry.partition(":")
        device, digest = device.strip(), digest.strip().lower()
        if not sep or not _DEVICE_RE.match(device):
            raise ValueError(f"entry {position} is not 'device:sha256hex'")
        if not _HASH_RE.match(digest):
            raise ValueError(f"entry {position} does not hold a 64-character hex SHA-256 hash")
        if device in tokens:
            raise ValueError(f"entry {position} repeats a device name")
        tokens[device] = digest
    if not tokens:
        raise ValueError("no token entries")
    return tokens


def _required(env: Mapping[str, str], name: str) -> str:
    value = env.get(name, "").strip()
    if not value:
        raise ConfigError(f"{name} is missing or empty")
    return value


def load_settings(env: Mapping[str, str]) -> Settings:
    database_url = _required(env, "DATABASE_URL")
    raw_tokens = _required(env, "API_TOKENS")
    try:
        api_tokens = parse_api_tokens(raw_tokens)
    except ValueError as exc:
        raise ConfigError(f"API_TOKENS is malformed: {exc}") from None
    return Settings(database_url=database_url, api_tokens=api_tokens)
