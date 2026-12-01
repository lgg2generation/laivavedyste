"""Pure-ASGI request guard (stdlib only, NFR-03).

Runs in front of every route. It answers before the app reads a single body
byte when:

- the request is anything but `GET /health` and lacks a valid
  `Authorization: Bearer <token>` → 401 `{"detail": "unauthorized"}` with
  `WWW-Authenticate: Bearer` (unknown paths too, so nothing about the routes
  leaks without a token);
- `Content-Length` is malformed → 400, or above the cap → 413.

Bodies without a length (chunked) are counted as they stream; past the cap
the app's response is replaced by 413. The device name of a valid token is
stored in `scope["state"]["device"]` (`request.state.device`).
"""

import json
from collections.abc import Awaitable, Callable, Mapping, MutableMapping
from typing import Any

from learn_backend.auth import verify_token

MAX_BODY_BYTES = 1024 * 1024

Scope = MutableMapping[str, Any]
Message = MutableMapping[str, Any]
Receive = Callable[[], Awaitable[Message]]
Send = Callable[[Message], Awaitable[None]]
ASGIApp = Callable[[Scope, Receive, Send], Awaitable[None]]


class _BodyTooLarge(Exception):
    pass


async def _send_json(
    send: Send, status: int, body: dict[str, str], headers: tuple[tuple[bytes, bytes], ...] = ()
) -> None:
    data = json.dumps(body).encode()
    await send(
        {
            "type": "http.response.start",
            "status": status,
            "headers": [
                (b"content-type", b"application/json"),
                (b"content-length", str(len(data)).encode()),
                *headers,
            ],
        }
    )
    await send({"type": "http.response.body", "body": data})


def _bearer_token(scope: Scope) -> str | None:
    for name, value in scope.get("headers", []):
        if name.lower() == b"authorization":
            scheme, _, token = value.decode("latin-1").partition(" ")
            if scheme.lower() == "bearer" and token.strip():
                return token.strip()
            return None
    return None


def _content_length(scope: Scope) -> int | None:
    """Declared length, None if absent; raises ValueError if malformed."""
    for name, value in scope.get("headers", []):
        if name.lower() == b"content-length":
            text = value.decode("latin-1").strip()
            if not text.isdigit():
                raise ValueError("malformed Content-Length")
            return int(text)
    return None


class RequestGuard:
    def __init__(
        self, app: ASGIApp, tokens: Mapping[str, str], max_body: int = MAX_BODY_BYTES
    ) -> None:
        self.app = app
        self.tokens = tokens
        self.max_body = max_body

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] == "websocket":
            # No websocket routes exist; any upgrade without a valid token is
            # closed (policy violation) before it reaches the app. (NFR-03)
            ws_device = verify_token(_bearer_token(scope), self.tokens)
            if ws_device is None:
                await send({"type": "websocket.close", "code": 1008})
                return
            scope.setdefault("state", {})["device"] = ws_device
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        if not (scope["method"] == "GET" and scope["path"] == "/health"):
            device = verify_token(_bearer_token(scope), self.tokens)
            if device is None:
                await _send_json(
                    send,
                    401,
                    {"detail": "unauthorized"},
                    ((b"www-authenticate", b"Bearer"),),
                )
                return
            scope.setdefault("state", {})["device"] = device

        try:
            declared = _content_length(scope)
        except ValueError:
            await _send_json(send, 400, {"detail": "malformed Content-Length"})
            return
        if declared is not None and declared > self.max_body:
            await _send_json(send, 413, {"detail": "request body too large"})
            return

        await self._call_with_cap(scope, receive, send)

    async def _call_with_cap(self, scope: Scope, receive: Receive, send: Send) -> None:
        received = 0
        too_large = False
        started = False
        replaced = False

        async def capped_receive() -> Message:
            nonlocal received, too_large
            if too_large:
                raise _BodyTooLarge
            message = await receive()
            if message["type"] == "http.request":
                received += len(message.get("body", b""))
                if received > self.max_body:
                    too_large = True
                    raise _BodyTooLarge
            return message

        async def guarded_send(message: Message) -> None:
            nonlocal started, replaced
            if too_large and not started:
                # The app may turn the receive error into its own 400; answer 413 instead.
                if not replaced:
                    replaced = True
                    await _send_json(send, 413, {"detail": "request body too large"})
                return
            if message["type"] == "http.response.start":
                started = True
            await send(message)

        try:
            await self.app(scope, capped_receive, guarded_send)
        except _BodyTooLarge:
            if started:
                raise
        if too_large and not replaced and not started:
            await _send_json(send, 413, {"detail": "request body too large"})
