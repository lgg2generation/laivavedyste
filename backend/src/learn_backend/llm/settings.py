"""Provider settings from env (stdlib only, NFR-01, SEC-02).

The provider key is read only here, inside `llm/` (the boundary check enforces
it). Errors name the variable, never its value; the key is hidden from repr.
"""

from collections.abc import Mapping, Sequence
from dataclasses import dataclass, field

from learn_backend.config import ConfigError
from learn_backend.llm import MODEL_ROLES, ModelRole

PROVIDERS = ("claude",)
KEY_VARIABLE = "ANTHROPIC_API_KEY"
# One model variable per role; a process requires only the roles it uses.
MODEL_VARIABLES: dict[ModelRole, str] = {
    "score": "LLM_MODEL_SCORE",
    "draft": "LLM_MODEL_DRAFT",
    "grade": "LLM_MODEL_GRADE",
}


@dataclass(frozen=True)
class LlmSettings:
    provider: str
    api_key: str = field(repr=False)
    model_score: str | None = None
    model_draft: str | None = None
    model_grade: str | None = None

    @property
    def models(self) -> dict[str, str]:
        """The configured roles' model names; an unconfigured role is left out."""
        names = {"score": self.model_score, "draft": self.model_draft, "grade": self.model_grade}
        return {role: name for role, name in names.items() if name}


def _required(env: Mapping[str, str], name: str) -> str:
    value = env.get(name, "").strip()
    if not value:
        raise ConfigError(f"{name} is missing or empty")
    return value


def load_llm_settings(env: Mapping[str, str], roles: Sequence[ModelRole]) -> LlmSettings:
    """The provider, its key and the model names of `roles` (the worker: score and
    draft; the grader: grade). Other roles' variables are not read."""
    unknown = [role for role in roles if role not in MODEL_ROLES]
    if unknown or not roles:
        raise ValueError("roles must be a non-empty list of model roles")
    provider = env.get("LLM_PROVIDER", "").strip() or "claude"
    if provider not in PROVIDERS:
        raise ConfigError(f"LLM_PROVIDER must be one of: {', '.join(PROVIDERS)}")
    api_key = _required(env, KEY_VARIABLE)
    models = {
        role: _required(env, MODEL_VARIABLES[role]) for role in MODEL_VARIABLES if role in roles
    }
    return LlmSettings(
        provider=provider,
        api_key=api_key,
        model_score=models.get("score"),
        model_draft=models.get("draft"),
        model_grade=models.get("grade"),
    )
