"""Safe fetcher for untrusted article URLs (stdlib only, SEC-03, design §4).

- http(s) only, port 80/443, no user info: anything else is refused before DNS.
- The host is resolved once per hop; if any address is not global unicast
  (`netpolicy.is_blocked_address`), nothing is connected.
- The connection goes to the checked address, never the name again, so a
  second DNS answer cannot swap in a private address (DNS rebinding).
- Every redirect target goes through the same checks; at most 5 redirects.
- One deadline (20 s) covers connecting, the TLS handshake and every read of every hop, headers
  included: each `recv` first sets the socket timeout to the time left.
- Bodies over 5 MiB are refused, and so are responses of a type the mode does not
  take: item mode (articles) takes HTML and plain text, feed mode (polling a news
  source, FR-20) takes RSS, Atom, XML and JSON. Every other rule is the same.

Only the worker uses this module; the API process never imports it (checked by
scripts/check_llm_boundary.py). Model output is never passed to it.
"""

import http.client
import io
import ipaddress
import selectors
import socket
import ssl
import time
from collections.abc import Buffer, Callable, Sequence
from dataclasses import dataclass
from typing import Any, Literal, Protocol
from urllib.parse import urljoin, urlsplit

from learn_backend.pipeline.netpolicy import IPAddress, is_blocked_address

MAX_BYTES = 5 * 1024 * 1024
ALLOWED_PORTS = {"http": (None, 80), "https": (None, 443)}
DEFAULT_PORTS = {"http": 80, "https": 443}
REDIRECT_STATUSES = frozenset({301, 302, 303, 307, 308})
TEXT_TYPES = frozenset({"text/html", "application/xhtml+xml", "text/plain"})
FEED_TYPES = frozenset(
    {
        "application/rss+xml",
        "application/atom+xml",
        "application/xml",
        "text/xml",
        "application/json",
    }
)
USER_AGENT = "LearnToUnlockBot/0.1 (+personal use)"
ACCEPT = "text/html,application/xhtml+xml,text/plain;q=0.8"
FEED_ACCEPT = (
    "application/rss+xml,application/atom+xml,application/xml;q=0.9,text/xml;q=0.9,"
    "application/json;q=0.8"
)
FetchMode = Literal["item", "feed"]
_MODES: dict[str, tuple[str, frozenset[str]]] = {
    "item": (ACCEPT, TEXT_TYPES),
    "feed": (FEED_ACCEPT, FEED_TYPES),
}
READ_CHUNK = 64 * 1024


class FetchError(Exception):
    """A fetch failed. `transient` errors (timeouts, resets, 5xx, 429) may be retried."""

    def __init__(self, message: str, *, transient: bool = False) -> None:
        super().__init__(message)
        self.transient = transient


@dataclass(frozen=True)
class Limits:
    max_bytes: int = MAX_BYTES
    total_s: float = 20.0
    connect_s: float = 5.0
    max_redirects: int = 5


@dataclass(frozen=True)
class Fetched:
    final_url: str
    status: int
    content_type: str
    body: bytes


class _Socket(Protocol):
    def recv_into(self, buffer: Buffer, nbytes: int = 0, /) -> int: ...
    def sendall(self, data: bytes, /) -> None: ...
    def settimeout(self, value: float | None, /) -> None: ...
    def close(self) -> None: ...


Resolve = Callable[..., Sequence[tuple[Any, ...]]]
Connect = Callable[[str, int, float], _Socket]
Policy = Callable[[IPAddress], bool]


def _connect(ip: str, port: int, timeout: float) -> socket.socket:
    return socket.create_connection((ip, port), timeout=timeout)


class _Deadline:
    def __init__(self, total_s: float, clock: Callable[[], float]) -> None:
        self._clock = clock
        self._end = clock() + total_s

    def remaining(self) -> float:
        left = self._end - self._clock()
        if left <= 0:
            raise FetchError("timeout", transient=True)
        return left


class _DeadlineRaw(io.RawIOBase):
    """Raw stream over a socket; every read is bounded by the overall deadline."""

    def __init__(self, sock: _Socket, deadline: _Deadline) -> None:
        self._sock = sock
        self._deadline = deadline

    def readable(self) -> bool:
        return True

    def readinto(self, buffer: Buffer) -> int:  # type: ignore[override]
        self._sock.settimeout(self._deadline.remaining())
        try:
            return self._sock.recv_into(buffer)
        except TimeoutError:
            raise FetchError("timeout", transient=True) from None


class _DeadlineSocket:
    """What `http.client` sees as its socket: sends and reads under the deadline."""

    def __init__(self, sock: _Socket, deadline: _Deadline) -> None:
        self._sock = sock
        self._deadline = deadline

    def makefile(self, mode: str, *args: object, **kwargs: object) -> io.BufferedReader:
        return io.BufferedReader(_DeadlineRaw(self._sock, self._deadline))

    def sendall(self, data: bytes) -> None:
        self._sock.settimeout(self._deadline.remaining())
        try:
            self._sock.sendall(data)
        except TimeoutError:
            raise FetchError("timeout", transient=True) from None

    def close(self) -> None:
        self._sock.close()


@dataclass(frozen=True)
class _Target:
    scheme: str
    host: str
    port: int
    request_target: str
    host_header: str


def _target(url: str) -> _Target:
    try:
        parts = urlsplit(url)
        port = parts.port
    except ValueError:
        raise FetchError("unsupported url") from None
    scheme = parts.scheme.lower()
    if (
        scheme not in ALLOWED_PORTS
        or port not in ALLOWED_PORTS[scheme]
        or parts.username is not None
        or parts.password is not None
        or "@" in parts.netloc
        or not parts.hostname
    ):
        raise FetchError("unsupported url")
    host = parts.hostname
    shown = f"[{host}]" if ":" in host else host
    if port is not None and port != DEFAULT_PORTS[scheme]:
        shown = f"{shown}:{port}"
    request_target = (parts.path or "/") + (f"?{parts.query}" if parts.query else "")
    return _Target(scheme, host, port or DEFAULT_PORTS[scheme], request_target, shown)


def _checked_address(target: _Target, resolve: Resolve, policy: Policy) -> str:
    try:
        answers = resolve(target.host, target.port, type=socket.SOCK_STREAM)
    except (OSError, UnicodeError):
        raise FetchError("dns error", transient=True) from None
    addresses: list[IPAddress] = []
    for answer in answers:
        raw = str(answer[4][0])
        try:
            addresses.append(ipaddress.ip_address(raw))
        except ValueError:
            raise FetchError("blocked address") from None
    if not addresses:
        raise FetchError("dns error", transient=True)
    if any(policy(address) for address in addresses):
        raise FetchError("blocked address")
    return str(addresses[0])


def _open(
    target: _Target, ip: str, connect: Connect, limits: Limits, deadline: _Deadline
) -> _Socket:
    try:
        sock = connect(ip, target.port, min(limits.connect_s, deadline.remaining()))
    except TimeoutError:
        raise FetchError("timeout", transient=True) from None
    except OSError:
        raise FetchError("connection failed", transient=True) from None
    if target.scheme == "https":
        try:
            sock = _tls_handshake(sock, target.host, deadline)  # type: ignore[arg-type]
        except FetchError:
            sock.close()
            raise
        except ssl.SSLError:
            sock.close()
            raise FetchError("tls error") from None
        except OSError:
            sock.close()
            raise FetchError("connection failed", transient=True) from None
    return sock


def _tls_handshake(sock: socket.socket, host: str, deadline: _Deadline) -> ssl.SSLSocket:
    """TLS with normal certificate and SNI checks; the whole handshake, however many
    reads it takes, must finish before the deadline (a peer dribbling handshake bytes
    cannot hold the worker)."""
    context = ssl.create_default_context()
    tls = context.wrap_socket(sock, server_hostname=host, do_handshake_on_connect=False)
    # A selector, not select.select: no FD_SETSIZE limit on the descriptor number.
    selector = selectors.DefaultSelector()
    try:
        tls.setblocking(False)
        selector.register(tls, selectors.EVENT_READ)
        while True:
            try:
                tls.do_handshake()
                break
            except ssl.SSLWantReadError:
                selector.modify(tls, selectors.EVENT_READ)
            except ssl.SSLWantWriteError:
                selector.modify(tls, selectors.EVENT_WRITE)
            if not selector.select(deadline.remaining()):
                raise FetchError("timeout", transient=True)
        tls.settimeout(deadline.remaining())
    except BaseException:
        tls.close()
        raise
    finally:
        selector.close()
    return tls


def _read_body(response: http.client.HTTPResponse, max_bytes: int) -> bytes:
    declared = response.getheader("Content-Length")
    if declared is not None and declared.strip().isdigit() and int(declared) > max_bytes:
        raise FetchError("too large")
    chunks: list[bytes] = []
    total = 0
    while True:
        chunk = response.read(min(READ_CHUNK, max_bytes + 1 - total))
        if not chunk:
            break
        chunks.append(chunk)
        total += len(chunk)
        if total > max_bytes:
            raise FetchError("too large")
    return b"".join(chunks)


def _hop(
    url: str,
    *,
    resolve: Resolve,
    connect: Connect,
    policy: Policy,
    limits: Limits,
    deadline: _Deadline,
    mode: FetchMode,
) -> tuple[int, str | None, str, bytes]:
    """One request. Returns (status, location, content type, body); body only for 2xx."""
    accept, allowed_types = _MODES[mode]
    target = _target(url)
    ip = _checked_address(target, resolve, policy)
    sock = _open(target, ip, connect, limits, deadline)
    connection = http.client.HTTPConnection(target.host, target.port)
    connection.sock = _DeadlineSocket(sock, deadline)  # type: ignore[assignment]
    try:
        connection.request(
            "GET",
            target.request_target,
            headers={
                "Host": target.host_header,
                "User-Agent": USER_AGENT,
                "Accept": accept,
                "Accept-Encoding": "identity",
                "Connection": "close",
            },
        )
        response = connection.getresponse()
        status = response.status
        if status in REDIRECT_STATUSES:
            return status, response.getheader("Location"), "", b""
        if status >= 400:
            raise FetchError(f"http {status}", transient=status >= 500 or status == 429)
        content_type = response.getheader("Content-Type") or ""
        if content_type.split(";", 1)[0].strip().lower() not in allowed_types:
            raise FetchError("unsupported content type")
        return status, None, content_type, _read_body(response, limits.max_bytes)
    except FetchError:
        raise
    except (http.client.IncompleteRead, ConnectionError):
        raise FetchError("connection failed", transient=True) from None
    except TimeoutError:
        raise FetchError("timeout", transient=True) from None
    except (http.client.HTTPException, ValueError):
        raise FetchError("bad http response") from None
    except OSError:
        raise FetchError("connection failed", transient=True) from None
    finally:
        connection.close()


def fetch(
    url: str,
    *,
    resolve: Resolve = socket.getaddrinfo,
    connect: Connect = _connect,
    policy: Policy = is_blocked_address,
    limits: Limits | None = None,
    clock: Callable[[], float] = time.monotonic,
    mode: FetchMode = "item",
) -> Fetched:
    """Fetch `url` under the SEC-03 rules. Raises FetchError (with `transient`).

    `mode` picks the Accept header and the content types taken: "item" for
    articles, "feed" for polling a news source."""
    if mode not in _MODES:
        raise ValueError(f"unknown fetch mode {mode!r}")
    limits = limits or Limits()
    deadline = _Deadline(limits.total_s, clock)
    current = url
    for _ in range(limits.max_redirects + 1):
        status, location, content_type, body = _hop(
            current,
            resolve=resolve,
            connect=connect,
            policy=policy,
            limits=limits,
            deadline=deadline,
            mode=mode,
        )
        if status not in REDIRECT_STATUSES:
            return Fetched(final_url=current, status=status, content_type=content_type, body=body)
        if not location:
            raise FetchError(f"http {status}")
        current = urljoin(current, location.strip())
    raise FetchError("too many redirects")
