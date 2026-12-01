"""NFR-03: the ASGI guard rejects unauthenticated or oversized requests before reading the body."""

import asyncio
import hashlib
import json

import pytest

from learn_backend.guard import MAX_BODY_BYTES, RequestGuard

TOKEN = "T-guard-token"
TOKENS = {"pixel8": hashlib.sha256(TOKEN.encode()).hexdigest()}


class FakeApp:
    """Inner app: reads the whole body, then answers 200 with what it saw."""

    def __init__(self) -> None:
        self.called = False
        self.scope: dict = {}

    async def __call__(self, scope, receive, send) -> None:
        self.called = True
        self.scope = scope
        body = b""
        while True:
            message = await receive()
            body += message.get("body", b"")
            if not message.get("more_body"):
                break
        await send({"type": "http.response.start", "status": 200, "headers": []})
        await send({"type": "http.response.body", "body": b"ok:%d" % len(body)})


def _run(method: str, path: str, headers: dict[str, str], chunks: list[bytes]):
    app = FakeApp()
    guard = RequestGuard(app, tokens=TOKENS)
    received_calls = 0
    sent: list[dict] = []
    pending = list(chunks) or [b""]

    async def receive() -> dict:
        nonlocal received_calls
        received_calls += 1
        chunk = pending.pop(0)
        return {"type": "http.request", "body": chunk, "more_body": bool(pending)}

    async def send(message: dict) -> None:
        sent.append(message)

    scope = {
        "type": "http",
        "method": method,
        "path": path,
        "headers": [(k.lower().encode(), v.encode()) for k, v in headers.items()],
    }
    asyncio.run(guard(scope, receive, send))
    start = next(m for m in sent if m["type"] == "http.response.start")
    body = b"".join(m.get("body", b"") for m in sent if m["type"] == "http.response.body")
    return app, received_calls, start, body


def _header(start: dict, name: str) -> str | None:
    for key, value in start["headers"]:
        if key.decode().lower() == name:
            return value.decode()
    return None


AUTH = {"Authorization": f"Bearer {TOKEN}"}


@pytest.mark.parametrize(
    "headers",
    [
        {},
        {"Authorization": "Bearer wrong"},
        {"Authorization": f"Basic {TOKEN}"},
        {"Authorization": TOKEN},
    ],
)
def test_nfr03_guard_rejects_before_reading_the_body(headers: dict) -> None:
    app, receives, start, body = _run(
        "POST", "/topics", {**headers, "Content-Type": "application/json"}, [b"{"]
    )

    assert start["status"] == 401
    assert _header(start, "www-authenticate") == "Bearer"
    assert json.loads(body) == {"detail": "unauthorized"}
    assert TOKEN.encode() not in body
    assert not app.called
    assert receives == 0


@pytest.mark.parametrize("path", ["/nothing", "/docs", "/openapi.json"])
def test_nfr03_guard_protects_every_path_but_health(path: str) -> None:
    assert _run("GET", path, {}, [])[2]["status"] == 401


def test_nfr03_health_passes_without_a_token() -> None:
    app, _, start, _ = _run("GET", "/health", {}, [])

    assert start["status"] == 200
    assert app.called


def test_nfr03_post_to_health_needs_a_token() -> None:
    assert _run("POST", "/health", {}, [b"x"])[2]["status"] == 401


def test_nfr03_valid_token_passes_and_records_the_device() -> None:
    app, _, start, body = _run("POST", "/topics", AUTH, [b"{}"])

    assert start["status"] == 200
    assert body == b"ok:2"
    assert app.scope["state"]["device"] == "pixel8"


def test_nfr03_declared_oversized_body_is_413_before_reading() -> None:
    headers = {**AUTH, "Content-Length": str(MAX_BODY_BYTES + 1)}

    app, receives, start, _ = _run("POST", "/topics", headers, [b"x"])

    assert start["status"] == 413
    assert not app.called
    assert receives == 0


@pytest.mark.parametrize("value", ["abc", "-1", "1, 2"])
def test_nfr03_malformed_content_length_is_400(value: str) -> None:
    app, _, start, _ = _run("POST", "/topics", {**AUTH, "Content-Length": value}, [b"x"])

    assert start["status"] == 400
    assert not app.called


def test_nfr03_streamed_body_over_the_cap_is_413() -> None:
    chunk = b"x" * (256 * 1024)

    _, _, start, body = _run("POST", "/topics", AUTH, [chunk] * 5)

    assert start["status"] == 413
    assert json.loads(body) == {"detail": "request body too large"}


def test_nfr03_body_at_the_cap_passes() -> None:
    chunk = b"x" * (256 * 1024)

    _, _, start, body = _run("POST", "/topics", AUTH, [chunk] * 4)

    assert start["status"] == 200
    assert body == b"ok:%d" % MAX_BODY_BYTES


def _run_websocket(headers: dict[str, str]):
    app = FakeApp()
    guard = RequestGuard(app, tokens=TOKENS)
    sent: list[dict] = []

    async def receive() -> dict:
        return {"type": "websocket.connect"}

    async def send(message: dict) -> None:
        sent.append(message)

    scope = {
        "type": "websocket",
        "path": "/anything",
        "headers": [(k.lower().encode(), v.encode()) for k, v in headers.items()],
    }
    asyncio.run(guard(scope, receive, send))
    return app, sent


def test_nfr03_websocket_without_token_is_closed_before_the_app() -> None:
    app, sent = _run_websocket({})
    assert not app.called
    assert sent == [{"type": "websocket.close", "code": 1008}]


def test_nfr03_websocket_with_wrong_token_is_closed() -> None:
    app, sent = _run_websocket({"Authorization": "Bearer nope"})
    assert not app.called
    assert sent == [{"type": "websocket.close", "code": 1008}]
