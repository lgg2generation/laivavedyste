"""A scripted provider for tests (stdlib only, NFR-01).

Each call takes the next scripted reply: a `FakeReply` (or a plain dict, with
zero usage), an exception to raise, or a callable taking the `FakeCall` and
returning either. Replies are validated against the call's schema exactly as
the real provider does, so an invalid reply raises `InvalidOutput`.
"""

from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass, field
from typing import Any

from learn_backend.llm import DataBlock, InvalidOutput, LlmResult, ModelRole, Usage
from learn_backend.llm.prompting import new_boundary, render_data_blocks
from learn_backend.llm.schema import validate


@dataclass(frozen=True)
class FakeReply:
    data: dict[str, Any]
    usage: Usage = field(default_factory=lambda: Usage(0, 0))


@dataclass(frozen=True)
class FakeCall:
    system: str
    data_blocks: list[DataBlock]
    schema: Mapping[str, Any]
    model_role: ModelRole
    max_tokens: int
    rendered: str


Scripted = FakeReply | dict[str, Any] | BaseException
Script = Scripted | Callable[[FakeCall], Scripted]


@dataclass
class FakeProvider:
    replies: list[Script] = field(default_factory=list)
    models: Mapping[str, str] = field(
        default_factory=lambda: {
            "score": "fake-score-model",
            "draft": "fake-draft-model",
            "grade": "fake-grade-model",
        }
    )
    name: str = "fake"
    calls: list[FakeCall] = field(default_factory=list)

    def model_for(self, role: ModelRole) -> str:
        return self.models[role]

    @property
    def roles(self) -> list[str]:
        return [call.model_role for call in self.calls]

    def complete_json(
        self,
        *,
        system: str,
        data_blocks: Sequence[DataBlock],
        schema: Mapping[str, Any],
        model_role: ModelRole,
        max_tokens: int,
    ) -> LlmResult:
        blocks = list(data_blocks)
        call = FakeCall(
            system=system,
            data_blocks=blocks,
            schema=schema,
            model_role=model_role,
            max_tokens=max_tokens,
            rendered=render_data_blocks(blocks, new_boundary(blocks)),
        )
        self.calls.append(call)
        if not self.replies:
            raise AssertionError("FakeProvider has no scripted reply left")
        script = self.replies.pop(0)
        reply = script(call) if callable(script) else script
        if isinstance(reply, BaseException):
            raise reply
        if isinstance(reply, dict):
            reply = FakeReply(reply)
        errors = validate(reply.data, schema)
        if errors:
            raise InvalidOutput(errors, reply.usage)
        return LlmResult(data=reply.data, usage=reply.usage, model=self.model_for(model_role))
