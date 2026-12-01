"""NFR-01: the Claude provider's request, retries and output checks, against a mock transport.

No request leaves the process: every test hands the provider an `httpx.MockTransport`.
"""

import json
from collections.abc import Callable
from typing import Any

import httpx
import pytest

from learn_backend.llm import (
    DataBlock,
    InvalidOutput,
    LlmResult,
    ProviderError,
    ProviderFatal,
    Usage,
    make_provider,
)
from learn_backend.llm.claude import ClaudeProvider
from learn_backend.llm.settings import LlmSettings
from llmhelpers import tool_reply

KEY = "test-key"
SCHEMA: dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "required": ["answer"],
    "properties": {"answer": {"type": "string", "minLength": 1}},
}
VALID_INPUT = {"answer": "42"}


class Recorder:
    def __init__(self, responses: list[httpx.Response | Exception]) -> None:
        self.responses = responses
        self.requests: list[httpx.Request] = []
        self.sleeps: list[float] = []

    def handler(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        response = self.responses.pop(0) if len(self.responses) > 1 else self.responses[0]
        if isinstance(response, Exception):
            raise response
        return response

    def provider(self) -> ClaudeProvider:
        return ClaudeProvider(
            api_key=KEY,
            models={"score": "score-model", "draft": "model-under-test"},
            transport=httpx.MockTransport(self.handler),
            sleep=self.sleeps.append,
        )


def call(provider: ClaudeProvider) -> LlmResult:
    return provider.complete_json(
        system="S",
        data_blocks=[DataBlock("article_text", "hello")],
        schema=SCHEMA,
        model_role="draft",
        max_tokens=3000,
    )


def test_nfr01_the_request_the_claude_provider_sends() -> None:
    recorder = Recorder([tool_reply(VALID_INPUT)])

    result = call(recorder.provider())

    [request] = recorder.requests
    assert request.method == "POST"
    assert str(request.url) == "https://api.anthropic.com/v1/messages"
    assert request.headers["x-api-key"] == KEY
    assert request.headers["anthropic-version"] == "2023-06-01"
    body = json.loads(request.content)
    assert body["model"] == "model-under-test"
    assert body["max_tokens"] == 3000
    assert body["system"] == "S"
    [message] = body["messages"]
    assert message["role"] == "user"
    text = message["content"]
    opening = text.index('<<<DATA name="article_text"')
    assert text.index("hello") > opening
    assert body["tools"][0]["input_schema"] == SCHEMA
    assert body["tools"][0]["name"] == "emit"
    assert body["tool_choice"] == {"type": "tool", "name": "emit"}
    assert result.data == VALID_INPUT
    assert result.usage == Usage(120, 80)
    assert result.model == "model-under-test"


def test_nfr01_retries_on_overload_then_success() -> None:
    recorder = Recorder(
        [
            httpx.Response(429, headers={"retry-after": "3"}),
            httpx.Response(529),
            tool_reply(VALID_INPUT),
        ]
    )

    result = call(recorder.provider())

    assert result.data == VALID_INPUT
    assert len(recorder.requests) == 3
    assert len(recorder.sleeps) == 2
    assert recorder.sleeps[0] == 3
    assert 3.2 <= recorder.sleeps[1] <= 4.8


def test_nfr01_retry_after_is_capped_at_60_seconds() -> None:
    recorder = Recorder(
        [httpx.Response(429, headers={"retry-after": "600"}), tool_reply({"answer": "x"})]
    )

    call(recorder.provider())

    assert recorder.sleeps == [60]


def test_nfr01_retries_give_up() -> None:
    recorder = Recorder([httpx.Response(503)])

    with pytest.raises(ProviderError) as raised:
        call(recorder.provider())

    assert raised.value.retryable is True
    assert raised.value.status == 503
    assert len(recorder.requests) == 4
    assert len(recorder.sleeps) == 3
    assert 1.6 <= recorder.sleeps[0] <= 2.4
    assert 6.4 <= recorder.sleeps[2] <= 9.6


def test_nfr01_connection_errors_are_retried() -> None:
    recorder = Recorder([httpx.ConnectError("refused"), tool_reply(VALID_INPUT)])

    assert call(recorder.provider()).data == VALID_INPUT
    assert len(recorder.requests) == 2


@pytest.mark.parametrize(
    ("status", "error", "retryable"),
    [
        (400, ProviderError, False),
        (404, ProviderError, False),
        (401, ProviderFatal, None),
        (403, ProviderFatal, None),
    ],
)
def test_nfr01_client_errors_are_not_retried(
    status: int, error: type[Exception], retryable: bool | None
) -> None:
    recorder = Recorder(
        [httpx.Response(status, json={"type": "error", "error": {"type": "x", "message": KEY}})]
    )

    with pytest.raises(error) as raised:
        call(recorder.provider())

    assert len(recorder.requests) == 1
    assert recorder.sleeps == []
    assert KEY not in str(raised.value)
    assert KEY not in repr(raised.value)
    if retryable is not None:
        assert isinstance(raised.value, ProviderError)
        assert raised.value.retryable is retryable
        assert raised.value.status == status


Reply = Callable[[], httpx.Response]


@pytest.mark.parametrize(
    "reply",
    [
        lambda: httpx.Response(
            200,
            json={
                "content": [{"type": "text", "text": "Sure!"}],
                "usage": {"input_tokens": 50, "output_tokens": 9},
            },
        ),
        lambda: tool_reply({"other": 1}, usage=(50, 9)),
    ],
    ids=["no tool call", "missing field"],
)
def test_nfr01_output_that_is_not_the_schema(reply: Reply) -> None:
    recorder = Recorder([reply()])

    with pytest.raises(InvalidOutput) as raised:
        call(recorder.provider())

    assert raised.value.usage == Usage(50, 9)
    assert raised.value.errors


def test_nfr01_a_reply_that_is_not_json_is_invalid_output() -> None:
    recorder = Recorder([httpx.Response(200, content=b"<html>")])

    with pytest.raises(InvalidOutput):
        call(recorder.provider())


def test_sec02_the_key_is_not_in_the_provider_repr() -> None:
    assert KEY not in repr(Recorder([]).provider())


def test_nfr01_make_provider_builds_the_claude_provider() -> None:
    settings = LlmSettings(
        provider="claude", api_key=KEY, model_score="score-model", model_draft="draft-model"
    )

    provider = make_provider(settings)

    assert isinstance(provider, ClaudeProvider)
    assert provider.model_for("score") == "score-model"
    assert provider.model_for("draft") == "draft-model"
    with pytest.raises(ValueError, match="grade"):
        provider.model_for("grade")


def _grade_call(provider: ClaudeProvider) -> LlmResult:
    return provider.complete_json(
        system="S",
        data_blocks=[DataBlock("learner_answer", "hello")],
        schema=SCHEMA,
        model_role="grade",
        max_tokens=800,
    )


def test_nfr01_grading_calls_use_the_grade_model() -> None:
    recorder = Recorder([tool_reply(VALID_INPUT)])
    provider = ClaudeProvider(
        api_key=KEY,
        models={"score": "s-model", "draft": "d-model", "grade": "g-model"},
        transport=httpx.MockTransport(recorder.handler),
        sleep=recorder.sleeps.append,
    )

    _grade_call(provider)

    [request] = recorder.requests
    assert json.loads(request.content)["model"] == "g-model"


def test_nfr01_a_role_without_a_model_sends_nothing() -> None:
    recorder = Recorder([tool_reply(VALID_INPUT)])

    with pytest.raises(ValueError, match="grade"):
        _grade_call(recorder.provider())

    assert recorder.requests == []


def test_nfr01_timed_out_attempts_are_counted() -> None:
    timeout = httpx.ReadTimeout("no reply")
    recorder = Recorder([timeout, timeout, httpx.Response(529), httpx.Response(529)])

    with pytest.raises(ProviderError) as raised:
        call(recorder.provider())

    assert len(recorder.requests) == 4
    assert (raised.value.status, raised.value.unconfirmed_attempts) == (529, 2)


def test_nfr01_a_success_after_a_timeout_reports_it() -> None:
    recorder = Recorder([httpx.ConnectTimeout("slow"), tool_reply(VALID_INPUT)])

    assert call(recorder.provider()).unconfirmed_attempts == 1


def test_nfr01_a_plain_success_has_no_unconfirmed_attempts() -> None:
    assert call(Recorder([tool_reply(VALID_INPUT)]).provider()).unconfirmed_attempts == 0
