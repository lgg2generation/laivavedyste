"""One provider interface for every model call (NFR-01), stdlib only.

Callers pass instructions as `system` and every piece of untrusted text as a
`DataBlock` (SEC-01); the provider returns a reply already validated against
the call's JSON schema. Callers name a role (`score`, `draft`), never a model:
model names come only from env (`llm.settings`).
"""

import re
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from typing import TYPE_CHECKING, Any, Literal, Protocol

if TYPE_CHECKING:
    from learn_backend.llm.settings import LlmSettings

ModelRole = Literal["score", "draft"]
MODEL_ROLES: tuple[ModelRole, ...] = ("score", "draft")

_BLOCK_NAME_RE = re.compile(r"[a-z_]+")


@dataclass(frozen=True)
class DataBlock:
    """Untrusted text for the model, rendered inside a fenced data block."""

    name: str
    text: str

    def __post_init__(self) -> None:
        if not isinstance(self.name, str) or not _BLOCK_NAME_RE.fullmatch(self.name):
            raise ValueError("data block name must match [a-z_]+")
        if not isinstance(self.text, str):
            raise ValueError("data block text must be a string")


@dataclass(frozen=True)
class Usage:
    input_tokens: int
    output_tokens: int

    @property
    def total(self) -> int:
        return self.input_tokens + self.output_tokens


@dataclass(frozen=True)
class LlmResult:
    data: dict[str, Any]
    usage: Usage
    model: str
    # Earlier attempts of this call that ended in a transport error or timeout.
    unconfirmed_attempts: int = 0


class ProviderError(Exception):
    """The call failed: network, 429/5xx after retries, or another 4xx.

    `status` is the HTTP status when there was one. The message never holds the
    key or prompt text.
    """

    def __init__(
        self,
        message: str,
        *,
        retryable: bool,
        status: int | None = None,
        unconfirmed_attempts: int | None = None,
    ) -> None:
        super().__init__(message)
        self.retryable = retryable
        self.status = status
        # Attempts that ended in a transport error or timeout: the model may have
        # used tokens for them without telling us. Defaults to 1 when the final
        # attempt itself had no HTTP status.
        if unconfirmed_attempts is None:
            unconfirmed_attempts = 1 if status is None else 0
        self.unconfirmed_attempts = unconfirmed_attempts


class ProviderFatal(Exception):
    """Authentication failed (401/403): the key is missing or wrong. The run stops."""


class InvalidOutput(Exception):
    """The reply was not a tool call matching the schema. Carries the tokens it used."""

    def __init__(self, errors: Sequence[str], usage: Usage, unconfirmed_attempts: int = 0) -> None:
        super().__init__("; ".join(errors[:3]) or "invalid output")
        self.errors = list(errors)
        self.usage = usage
        self.unconfirmed_attempts = unconfirmed_attempts


class Provider(Protocol):
    name: str

    def model_for(self, role: ModelRole) -> str: ...

    def complete_json(
        self,
        *,
        system: str,
        data_blocks: Sequence[DataBlock],
        schema: Mapping[str, Any],
        model_role: ModelRole,
        max_tokens: int,
    ) -> LlmResult: ...


def make_provider(settings: "LlmSettings") -> Provider:
    """The configured provider. Only `claude` exists now; a local one comes later."""
    if settings.provider == "claude":
        # Imported here so the stdlib parts of `llm` load without httpx.
        from learn_backend.llm.claude import ClaudeProvider

        return ClaudeProvider(
            api_key=settings.api_key,
            models={"score": settings.model_score, "draft": settings.model_draft},
        )
    raise ValueError("unknown LLM provider")
