---
key: streaming
topic: phase-1
title: Streaming responses
source: https://platform.claude.com/docs/en/build-with-claude/streaming
---
# Streaming responses

A model generates its answer one token at a time. Without streaming, your client waits for the last token before it sees the first. With streaming, the provider sends pieces as they are produced, so users start reading almost immediately.

## What streaming changes, and what it doesn't

Two latencies matter:

- **Time to first token (TTFT):** how long until the first piece arrives. Streaming makes this what the user feels.
- **Total time:** until the last token. Streaming does **not** make this shorter; the model generates at the same speed.

Streaming also protects long generations. Anthropic recommends streaming (or batches) for requests that may run for many minutes, because networks drop idle HTTP connections that wait too long for a response.

## The wire format: server-sent events

LLM APIs stream over **server-sent events** (SSE): a normal HTTP response with `Content-Type: text/event-stream`, made of `event:` and `data:` lines, with a blank line after each event.

Anthropic's stream has a fixed structure:

```text
event: message_start
data: {"type": "message_start", "message": {"usage": {"input_tokens": 25, ...}, ...}}

event: content_block_start
data: {"type": "content_block_start", "index": 0, "content_block": {"type": "text", "text": ""}}

event: content_block_delta
data: {"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": "Hello"}}

event: content_block_stop
data: {"type": "content_block_stop", "index": 0}

event: message_delta
data: {"type": "message_delta", "delta": {"stop_reason": "end_turn"}, "usage": {"output_tokens": 15}}

event: message_stop
data: {"type": "message_stop"}
```

The `stop_reason` and the output token count arrive in `message_delta` near the end; its usage figures are cumulative, so take the latest value rather than adding them up. `ping` events can appear anywhere, and providers add new event types over time, so a parser should ignore types it does not know.

OpenAI's Chat Completions streams `data:` chunks whose `choices[0].delta` holds the new text, and ends with `data: [DONE]`. Usage is only included if you ask for it with `stream_options: {"include_usage": true}`. The Responses API streams typed events instead, such as `response.output_text.delta` and `response.completed`.

## Streaming tool calls and JSON

Tool arguments stream as fragments of a JSON string (Anthropic: `input_json_delta` with `partial_json`). A fragment like `{"order_id": "A-10` is not parseable. Concatenate the fragments per content block and parse once the block ends (`content_block_stop`). The same applies to streamed structured output: show progress if you like, but validate only the complete text.

## Errors after a 200

Once the stream has started, the HTTP status is already 200. If the provider then fails — for example, it is overloaded — it sends an `error` event inside the stream and ends it. SDKs turn that into an exception; their automatic retries cover the initial request, not a stream that already started. Your code must treat whatever arrived as **incomplete**: discard it and retry, or keep the text received so far and ask the model to continue from it. Tool calls and partial JSON can't be resumed; request them again.

## Relaying a stream through FastAPI

When your backend sits between the app and the provider, pass the stream through instead of buffering it:

```python
import json
from collections.abc import AsyncIterator

import httpx
from fastapi.responses import StreamingResponse


async def text_deltas(client: httpx.AsyncClient, body: dict) -> AsyncIterator[str]:
    async with client.stream("POST", "/v1/messages", json={**body, "stream": True}) as response:
        response.raise_for_status()
        async for line in response.aiter_lines():
            if not line.startswith("data: "):
                continue
            event = json.loads(line.removeprefix("data: "))
            if event["type"] == "content_block_delta" and event["delta"]["type"] == "text_delta":
                yield event["delta"]["text"]
            elif event["type"] == "error":
                raise RuntimeError(event["error"]["type"])


def relay(client: httpx.AsyncClient, body: dict) -> StreamingResponse:
    return StreamingResponse(text_deltas(client, body), media_type="text/plain")
```

Two deployment details: a reverse proxy such as nginx may buffer responses unless told not to (for example with an `X-Accel-Buffering: no` header), and when the client disconnects you should close the upstream stream so the provider stops generating tokens nobody will read.

## Key points

- Streaming improves time to first token, not total generation time, and keeps long requests from idling out.
- The transport is server-sent events; Anthropic's sequence is `message_start` → content blocks with deltas → `message_delta` (stop reason, usage) → `message_stop`.
- OpenAI Chat Completions ends with `[DONE]` and needs `stream_options.include_usage` for token usage.
- Concatenate partial JSON and parse at the end of the block.
- Errors can arrive after a 200: treat the partial output as incomplete.

<!-- cards -->

### recall ttft
Q: Which latency does streaming improve: total generation time or time to first token?
A: Time to first token
Why: The model generates at the same speed; users just see text sooner.

### recall sse
Q: What wire format do LLM streaming APIs use?
A: Server-sent events (text/event-stream)
Why: event: and data: lines over one HTTP response, a blank line between events.

### mcq stop-reason-event
Q: In an Anthropic stream, which event carries the stop_reason and final output token count?
- [x] message_delta
- [ ] message_start
- [ ] content_block_stop
- [ ] ping
Why: Its usage counts are cumulative; message_stop follows it.

### recall partial-json
Q: How do you turn streamed tool-call arguments into an object?
A: Concatenate the fragments, parse when the block ends
Why: Each partial_json fragment on its own is usually not valid JSON.

### recall error-after-200
Q: A stream started with HTTP 200, then sent an error event. What is the output so far?
A: Incomplete: discard and retry, or ask to continue
Why: SDKs raise an exception; their automatic retries cover the initial request, not a started stream.

### recall stream-usage
Q: How do you get token usage from an OpenAI Chat Completions stream?
A: Set stream_options include_usage to true
Why: Without it the stream carries no usage chunk.

### explain why-streaming
Q: Explain, as to a colleague, what streaming improves and what it does not.
A: Streaming cuts time to first token, not total generation time; it keeps long requests from idling out; events arrive as server-sent events ending with usage and stop reason; an error can arrive after a 200, so treat partial output as incomplete.
