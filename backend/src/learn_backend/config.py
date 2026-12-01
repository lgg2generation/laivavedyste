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


@dataclass(frozen=True)
class Settings:
    database_url: str = field(repr=False)
    api_tokens: Mapping[str, str] = field(repr=False)


def _required(env: Mapping[str, str], name: str) -> str:
    value = env.get(name, "").strip()
    if not value:
        raise ConfigError(f"{name} is missing or empty")
    return value


def load_settings(env: Mapping[str, str]) -> Settings:
    database_url = _required(env, "DATABASE_URL")
    raw_tokens = _required(env, "API_TOKENS")
    try:
        api_tokens = parse_tokens(raw_tokens)
    except ValueError as exc:
        raise ConfigError(f"API_TOKENS is malformed: {exc}") from None
    return Settings(database_url=database_url, api_tokens=api_tokens)
