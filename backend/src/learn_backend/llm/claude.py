"""Claude provider: the Anthropic Messages API over httpx (NFR-01).

The schema is sent as the input schema of one forced tool, `emit`; the tool
call's input is the reply, validated locally before it is returned. Untrusted
text goes only into the user message as fenced data blocks (SEC-01). The key
is never logged, never in an error message and not in repr (SEC-02).
"""

import json
import random
import time
from collections.abc import Callable, Mapping, Sequence
from typing import Any

import httpx

from learn_backend.llm import (
    DataBlock,
    InvalidOutput,
    LlmResult,
    ModelRole,
    ProviderError,
    ProviderFatal,
    Usage,
)
from learn_backend.llm.prompting import new_boundary, render_data_blocks
from learn_backend.llm.schema import validate

API_URL = "https://api.anthropic.com/v1/messages"
API_VERSION = "2023-06-01"
TOOL_NAME = "emit"
TIMEOUT_S = 60.0
RETRY_STATUSES = frozenset({429, 500, 502, 503, 504, 529})
FATAL_STATUSES = frozenset({401, 403})
BACKOFF_S = (2.0, 4.0, 8.0)
JITTER = 0.2
MAX_RETRY_AFTER_S = 60.0


def _retry_after(response: httpx.Response) -> float | None:
    raw = response.headers.get("retry-after", "").strip()
    try:
        seconds = float(raw)
    except ValueError:
        return None
    if seconds != seconds or seconds < 0:  # NaN or negative
        return None
    return min(seconds, MAX_RETRY_AFTER_S)


def _usage(body: Mapping[str, Any]) -> Usage:
    usage = body.get("usage")
    if not isinstance(usage, Mapping):
        return Usage(0, 0)

    def count(name: str) -> int:
        value = usage.get(name)
        return value if isinstance(value, int) and not isinstance(value, bool) and value >= 0 else 0

    return Usage(count("input_tokens"), count("output_tokens"))


class ClaudeProvider:
    name = "claude"

    def __init__(
        self,
        *,
        api_key: str,
        models: Mapping[str, str],
        transport: httpx.BaseTransport | None = None,
        sleep: Callable[[float], None] = time.sleep,
        jitter: Callable[[float, float], float] = random.uniform,
    ) -> None:
        self._api_key = api_key
        self._models = dict(models)
        self._sleep = sleep
        self._jitter = jitter
        self._client = httpx.Client(timeout=TIMEOUT_S, transport=transport, trust_env=False)

    def __repr__(self) -> str:
        return f"ClaudeProvider(models={self._models!r})"

    def close(self) -> None:
        self._client.close()

    def model_for(self, role: ModelRole) -> str:
        """The role's model name; ValueError before any request when none is configured."""
        model = self._models.get(role)
        if not model:
            raise ValueError(f"no model configured for role {role}")
        return model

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
        model = self.model_for(model_role)
        body = {
            "model": model,
            "max_tokens": max_tokens,
            "system": system,
            "messages": [
                {"role": "user", "content": render_data_blocks(blocks, new_boundary(blocks))}
            ],
            "tools": [
                {
                    "name": TOOL_NAME,
                    "description": "Return the result. This is the only output.",
                    "input_schema": dict(schema),
                }
            ],
            "tool_choice": {"type": "tool", "name": TOOL_NAME},
            "temperature": 0,
        }
        response, unconfirmed = self._post(body)
        try:
            reply = response.json()
        except ValueError:
            raise InvalidOutput(["reply is not JSON"], Usage(0, 0), unconfirmed) from None
        if not isinstance(reply, Mapping):
            raise InvalidOutput(["reply is not a JSON object"], Usage(0, 0), unconfirmed)
        usage = _usage(reply)
        tool_input = self._tool_input(reply)
        if tool_input is None:
            raise InvalidOutput([f"reply has no {TOOL_NAME} tool call"], usage, unconfirmed)
        errors = validate(tool_input, schema)
        if errors:
            raise InvalidOutput(errors, usage, unconfirmed)
        return LlmResult(
            data=tool_input, usage=usage, model=model, unconfirmed_attempts=unconfirmed
        )

    @staticmethod
    def _tool_input(reply: Mapping[str, Any]) -> dict[str, Any] | None:
        content = reply.get("content")
        if not isinstance(content, list):
            return None
        for block in content:
            if (
                isinstance(block, Mapping)
                and block.get("type") == "tool_use"
                and block.get("name") == TOOL_NAME
                and isinstance(block.get("input"), dict)
            ):
                return block["input"]
        return None

    def _post(self, body: Mapping[str, Any]) -> tuple[httpx.Response, int]:
        """The response and how many earlier attempts ended without one."""
        headers = {
            "x-api-key": self._api_key,
            "anthropic-version": API_VERSION,
            "content-type": "application/json",
        }
        content = json.dumps(body).encode("utf-8")
        attempt = 0
        unconfirmed = 0
        while True:
            status: int | None = None
            wait: float | None = None
            try:
                response = self._client.post(API_URL, headers=headers, content=content)
            except httpx.TransportError as exc:
                unconfirmed += 1
                failure = f"provider connection error ({type(exc).__name__})"
            else:
                status = response.status_code
                if status < 400:
                    return response, unconfirmed
                if status in FATAL_STATUSES:
                    raise ProviderFatal(f"provider rejected the API key (http {status})")
                failure = f"provider error http {status}"
                if status not in RETRY_STATUSES:
                    raise ProviderError(
                        failure, retryable=False, status=status, unconfirmed_attempts=unconfirmed
                    )
                wait = _retry_after(response)
            if attempt >= len(BACKOFF_S):
                raise ProviderError(
                    failure, retryable=True, status=status, unconfirmed_attempts=unconfirmed
                )
            if wait is None:
                base = BACKOFF_S[attempt]
                wait = base * self._jitter(1 - JITTER, 1 + JITTER)
            self._sleep(wait)
            attempt += 1
