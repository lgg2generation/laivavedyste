"""Anthropic Messages API replies for `httpx.MockTransport` tests (import as
`from llmhelpers import ...`). Needs httpx, so not for tests/unit."""

from typing import Any

import httpx


def tool_reply(tool_input: object, usage: tuple[int, int] = (120, 80)) -> httpx.Response:
    """A 200 reply whose only content is an `emit` tool call with `tool_input`."""
    body: dict[str, Any] = {
        "id": "msg_1",
        "type": "message",
        "role": "assistant",
        "content": [{"type": "tool_use", "id": "tu_1", "name": "emit", "input": tool_input}],
        "stop_reason": "tool_use",
        "usage": {"input_tokens": usage[0], "output_tokens": usage[1]},
    }
    return httpx.Response(200, json=body)
