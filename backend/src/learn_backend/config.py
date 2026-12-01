"""Settings from environment variables (stdlib only).

The backend refuses to start without a database URL and at least one device
token hash, so it can never run open (NFR-03). Error messages name the
variable but never echo its value (SEC-02).
"""

from collections.abc import Mapping
from dataclasses import dataclass, field

from learn_backend.auth import parse_tokens


class ConfigError(Exception):
    """Configuration is missing or malformed. The message never holds a secret value."""


DEFAULT_SESSION_MAX_REVIEWS = 20
SESSION_MAX_REVIEWS_RANGE = (1, 200)


@dataclass(frozen=True)
class Settings:
    database_url: str = field(repr=False)
    api_tokens: Mapping[str, str] = field(repr=False)
    # Most cards not yet seen today that one local day's session returns (FR-01).
    session_max_reviews: int = DEFAULT_SESSION_MAX_REVIEWS


def _required(env: Mapping[str, str], name: str) -> str:
    value = env.get(name, "").strip()
    if not value:
        raise ConfigError(f"{name} is missing or empty")
    return value


def _session_max_reviews(env: Mapping[str, str]) -> int:
    raw = env.get("SESSION_MAX_REVIEWS", "").strip()
    if not raw:
        return DEFAULT_SESSION_MAX_REVIEWS
    low, high = SESSION_MAX_REVIEWS_RANGE
    # ASCII digits only: int() would also accept "+5", "1_0" and non-Latin digits.
    if not (raw.isascii() and raw.isdigit()) or not low <= int(raw) <= high:
        raise ConfigError(f"SESSION_MAX_REVIEWS must be a whole number from {low} to {high}")
    return int(raw)


def load_settings(env: Mapping[str, str]) -> Settings:
    database_url = _required(env, "DATABASE_URL")
    raw_tokens = _required(env, "API_TOKENS")
    try:
        api_tokens = parse_tokens(raw_tokens)
    except ValueError as exc:
        raise ConfigError(f"API_TOKENS is malformed: {exc}") from None
    return Settings(
        database_url=database_url,
        api_tokens=api_tokens,
        session_max_reviews=_session_max_reviews(env),
    )
