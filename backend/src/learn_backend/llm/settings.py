"""Provider settings from env (stdlib only, NFR-01, SEC-02).

The provider key is read only here, inside `llm/` (the boundary check enforces
it). Errors name the variable, never its value; the key is hidden from repr.
"""

from collections.abc import Mapping
from dataclasses import dataclass, field

from learn_backend.config import ConfigError

PROVIDERS = ("claude",)
KEY_VARIABLE = "ANTHROPIC_API_KEY"


@dataclass(frozen=True)
class LlmSettings:
    provider: str
    api_key: str = field(repr=False)
    model_score: str
    model_draft: str


def _required(env: Mapping[str, str], name: str) -> str:
    value = env.get(name, "").strip()
    if not value:
        raise ConfigError(f"{name} is missing or empty")
    return value


def load_llm_settings(env: Mapping[str, str]) -> LlmSettings:
    provider = env.get("LLM_PROVIDER", "").strip() or "claude"
    if provider not in PROVIDERS:
        raise ConfigError(f"LLM_PROVIDER must be one of: {', '.join(PROVIDERS)}")
    return LlmSettings(
        provider=provider,
        api_key=_required(env, KEY_VARIABLE),
        model_score=_required(env, "LLM_MODEL_SCORE"),
        model_draft=_required(env, "LLM_MODEL_DRAFT"),
    )
