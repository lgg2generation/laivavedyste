"""SEC-03: the news fetcher refuses non-public addresses, re-checks redirects, caps size and time.

No test leaves the machine: resolvers and `connect` are fakes, and the server
tests use a local `http.server` on 127.0.0.1 with a policy that allows only it.
URLs keep port 80 (the fetcher allows only 80/443); the test `connect` sends
the connection to the local server's real port.
"""

import ipaddress
import socket
import threading
import time
from collections.abc import Callable, Iterator
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, ClassVar

import pytest

from learn_backend.pipeline.fetch import MAX_BYTES, FetchError, FetchMode, Limits, fetch

PUBLIC = "93.184.216.34"
SIX_MIB = 6 * 1024 * 1024
OK_RESPONSE = (
    b"HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
    b"Content-Length: 12\r\nConnection: close\r\n\r\n<p>hello</p>"
)


def addrinfo(*ips: str) -> Callable[..., list[tuple[Any, ...]]]:
    def resolve(host: str, port: int, type: int = 0) -> list[tuple[Any, ...]]:
        return [
            (
                socket.AF_INET6 if ":" in ip else socket.AF_INET,
                socket.SOCK_STREAM,
                6,
                "",
                (ip, port),
            )
            for ip in ips
        ]

    return resolve


class ConnectSpy:
    """Records connect calls; serves a canned response over a socketpair."""

    def __init__(self, response: bytes = OK_RESPONSE) -> None:
        self.response = response
        self.calls: list[tuple[str, int]] = []
        self._peers: list[socket.socket] = []

    def __call__(self, ip: str, port: int, timeout: float) -> socket.socket:
        self.calls.append((ip, port))
        ours, theirs = socket.socketpair()
        theirs.sendall(self.response)
        theirs.shutdown(socket.SHUT_WR)
        self._peers.append(theirs)
        return ours

    def close(self) -> None:
        for peer in self._peers:
            peer.close()


@pytest.fixture
def spy() -> Iterator[ConnectSpy]:
    connect = ConnectSpy()
    yield connect
    connect.close()


def test_sec03_a_host_resolving_to_a_private_address_is_refused(spy: ConnectSpy) -> None:
    for resolve in (addrinfo("192.168.1.10"), addrinfo(PUBLIC, "10.0.0.1")):
        with pytest.raises(FetchError) as raised:
            fetch("https://intranet.example/feed", resolve=resolve, connect=spy)

        assert str(raised.value) == "blocked address"
        assert raised.value.transient is False
    assert spy.calls == []


def test_sec03_the_checked_address_is_the_one_connected_to(spy: ConnectSpy) -> None:
    answers = iter([[PUBLIC]])
    lookups: list[str] = []

    def resolve(host: str, port: int, type: int = 0) -> list[tuple[Any, ...]]:
        lookups.append(host)
        ips = next(answers, ["127.0.0.1"])
        return addrinfo(*ips)(host, port, type)

    result = fetch("http://news.example/a", resolve=resolve, connect=spy)

    assert lookups == ["news.example"]
    assert spy.calls == [(PUBLIC, 80)]
    assert result.status == 200
    assert result.body == b"<p>hello</p>"
    assert result.final_url == "http://news.example/a"


@pytest.mark.parametrize(
    "url",
    [
        "ftp://example.com/x",
        "file:///etc/passwd",
        "http://example.com:8080/",
        "https://user@example.com/",
        "gopher://example.com/",
        "http:///nohost",
        "http://example.com:99999/",
    ],
)
def test_sec03_unsupported_urls_are_refused_before_resolving(url: str, spy: ConnectSpy) -> None:
    lookups: list[str] = []

    def resolve(host: str, port: int, type: int = 0) -> list[tuple[Any, ...]]:
        lookups.append(host)
        return addrinfo(PUBLIC)(host, port, type)

    with pytest.raises(FetchError) as raised:
        fetch(url, resolve=resolve, connect=spy)

    assert str(raised.value) == "unsupported url"
    assert raised.value.transient is False
    assert lookups == []
    assert spy.calls == []


@pytest.mark.parametrize("host", ["2130706433", "0x7f.1", "[::1]", "127.1"])
def test_sec03_ip_literal_hosts_go_through_the_policy(host: str, spy: ConnectSpy) -> None:
    with pytest.raises(FetchError, match="blocked address"):
        fetch(f"http://{host}/", connect=spy)
    assert spy.calls == []


# Local test server


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    routes: ClassVar[dict[str, Callable[["Handler"], None]]] = {}
    hits: ClassVar[list[str]] = []
    accepts: ClassVar[list[str]] = []
    release = threading.Event()

    def do_GET(self) -> None:
        type(self).hits.append(self.path)
        type(self).accepts.append(self.headers.get("Accept", ""))
        try:
            self.routes[self.path.split("?")[0]](self)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, format: str, *args: Any) -> None:
        pass

    def reply(self, status: int, body: bytes, content_type: str = "text/html") -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def _redirect_to_metadata(h: Handler) -> None:
    h.send_response(302)
    h.send_header("Location", "http://169.254.169.254/latest/meta-data/")
    h.send_header("Content-Length", "0")
    h.end_headers()


def _redirect_to_self(h: Handler) -> None:
    h.send_response(302)
    h.send_header("Location", "/loop")
    h.send_header("Content-Length", "0")
    h.end_headers()


def _redirect_to_ok(h: Handler) -> None:
    h.send_response(301)
    h.send_header("Location", "/ok")
    h.send_header("Content-Length", "0")
    h.end_headers()


def _big_with_length(h: Handler) -> None:
    h.send_response(200)
    h.send_header("Content-Type", "text/html")
    h.send_header("Content-Length", str(SIX_MIB))
    h.end_headers()
    h.wfile.write(b"a" * SIX_MIB)


def _big_chunked(h: Handler) -> None:
    h.send_response(200)
    h.send_header("Content-Type", "text/html")
    h.send_header("Transfer-Encoding", "chunked")
    h.end_headers()
    chunk = b"a" * 65536
    for _ in range(SIX_MIB // len(chunk)):
        h.wfile.write(b"%x\r\n%s\r\n" % (len(chunk), chunk))
    h.wfile.write(b"0\r\n\r\n")


def _stall(h: Handler) -> None:
    h.send_response(200)
    h.send_header("Content-Type", "text/html")
    h.send_header("Content-Length", "100")
    h.end_headers()
    h.wfile.flush()
    Handler.release.wait(5)


def _dribble(h: Handler) -> None:
    head = b"HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 2\r\n\r\nhi"
    for byte in head:
        if Handler.release.is_set():
            return
        h.wfile.write(bytes([byte]))
        h.wfile.flush()
        time.sleep(0.2)


Handler.routes = {
    "/ok": lambda h: h.reply(200, b"<p>ok</p>"),
    "/meta": _redirect_to_metadata,
    "/loop": _redirect_to_self,
    "/moved": _redirect_to_ok,
    "/big": _big_with_length,
    "/big-chunked": _big_chunked,
    "/stall": _stall,
    "/dribble": _dribble,
    "/pdf": lambda h: h.reply(200, b"%PDF-1.4", "application/pdf"),
    "/latin1": lambda h: h.reply(200, "café".encode("latin-1"), "text/html; charset=iso-8859-1"),
    "/plain": lambda h: h.reply(200, b"plain", "text/plain"),
    "/atom": lambda h: h.reply(200, b"<feed/>", "application/atom+xml; charset=utf-8"),
    "/xml": lambda h: h.reply(200, b"<rss/>", "application/xml"),
    "/none": lambda h: h.reply(200, b"x", ""),
    "/busy": lambda h: h.reply(503, b"busy"),
    "/gone": lambda h: h.reply(404, b"gone"),
    "/limited": lambda h: h.reply(429, b"slow down"),
}


class CountingSocket:
    """Proxy that counts the bytes the fetcher receives."""

    def __init__(self, sock: socket.socket, counter: list[int]) -> None:
        self._sock = sock
        self._counter = counter

    def recv_into(self, buffer: Any, nbytes: int = 0) -> int:
        n = self._sock.recv_into(buffer, nbytes)
        self._counter[0] += n
        return n

    def __getattr__(self, name: str) -> Any:
        return getattr(self._sock, name)


def local_resolve(host: str, port: int, type: int = 0) -> list[tuple[Any, ...]]:
    """IP literals resolve to themselves (as getaddrinfo does); names to 127.0.0.1."""
    try:
        ipaddress.ip_address(host)
    except ValueError:
        return addrinfo("127.0.0.1")(host, port, type)
    return addrinfo(host)(host, port, type)


class LocalServer:
    def __init__(self) -> None:
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.connects: list[tuple[str, int]] = []
        self.received = [0]

    def connect(self, ip: str, port: int, timeout: float) -> Any:
        self.connects.append((ip, port))
        sock = socket.create_connection((ip, self.port), timeout=timeout)
        return CountingSocket(sock, self.received)

    def fetch(self, path: str, limits: Limits | None = None, mode: FetchMode = "item") -> Any:
        return fetch(
            f"http://127.0.0.1{path}",
            mode=mode,
            resolve=local_resolve,
            connect=self.connect,
            policy=lambda ip: str(ip) != "127.0.0.1",
            limits=limits or Limits(),
        )

    def close(self) -> None:
        Handler.release.set()
        self.server.shutdown()
        self.server.server_close()


@pytest.fixture
def server() -> Iterator[LocalServer]:
    Handler.hits = []
    Handler.accepts = []
    Handler.release = threading.Event()
    local = LocalServer()
    yield local
    local.close()


def test_sec03_a_plain_fetch_returns_the_body(server: LocalServer) -> None:
    result = server.fetch("/ok")

    assert (result.status, result.body) == (200, b"<p>ok</p>")
    assert result.content_type == "text/html"


def test_sec03_redirects_are_followed(server: LocalServer) -> None:
    result = server.fetch("/moved")

    assert result.final_url == "http://127.0.0.1/ok"
    assert result.body == b"<p>ok</p>"


def test_sec03_redirects_are_re_checked(server: LocalServer) -> None:
    with pytest.raises(FetchError) as raised:
        server.fetch("/meta")

    assert str(raised.value) == "blocked address"
    assert all(ip != "169.254.169.254" for ip, _ in server.connects)


def test_sec03_too_many_redirects(server: LocalServer) -> None:
    with pytest.raises(FetchError, match="too many redirects"):
        server.fetch("/loop")

    assert len(Handler.hits) == 6


@pytest.mark.parametrize("path", ["/big", "/big-chunked"])
def test_sec03_bodies_over_5_mib_are_refused(server: LocalServer, path: str) -> None:
    with pytest.raises(FetchError) as raised:
        server.fetch(path)

    assert str(raised.value) == "too large"
    assert raised.value.transient is False
    # Body bytes at most cap + 1, plus headers, chunk framing and one read buffer.
    assert server.received[0] <= MAX_BYTES + 1 + 128 * 1024


@pytest.mark.parametrize("path", ["/stall", "/dribble"])
def test_sec03_the_deadline_covers_headers_and_body(server: LocalServer, path: str) -> None:
    started = time.monotonic()

    with pytest.raises(FetchError) as raised:
        server.fetch(path, Limits(total_s=1.0))

    assert str(raised.value) == "timeout"
    assert raised.value.transient is True
    assert time.monotonic() - started < 3


def test_sec03_only_text_responses_are_accepted(server: LocalServer) -> None:
    with pytest.raises(FetchError) as pdf:
        server.fetch("/pdf")
    assert (str(pdf.value), pdf.value.transient) == ("unsupported content type", False)

    with pytest.raises(FetchError, match="unsupported content type"):
        server.fetch("/none")

    latin1 = server.fetch("/latin1")
    assert latin1.body == "café".encode("latin-1")
    assert latin1.content_type == "text/html; charset=iso-8859-1"
    assert server.fetch("/plain").body == b"plain"


def test_sec03_feed_mode_accepts_feed_types_item_mode_does_not(server: LocalServer) -> None:
    feed = server.fetch("/atom", mode="feed")

    assert feed.body == b"<feed/>"
    assert "application/atom+xml" in Handler.accepts[-1]
    with pytest.raises(FetchError) as item:
        server.fetch("/xml")
    assert (str(item.value), item.value.transient) == ("unsupported content type", False)
    assert "application/atom+xml" not in Handler.accepts[-1]


@pytest.mark.parametrize("path", ["/xml", "/atom"])
def test_sec03_feed_mode_takes_every_feed_type_but_no_html(server: LocalServer, path: str) -> None:
    assert server.fetch(path, mode="feed").status == 200
    for other in ("/ok", "/plain", "/pdf"):
        with pytest.raises(FetchError, match="unsupported content type"):
            server.fetch(other, mode="feed")


def test_sec03_feed_mode_keeps_the_address_rules(spy: ConnectSpy) -> None:
    with pytest.raises(FetchError, match="blocked address"):
        fetch("https://feeds.example/rss", mode="feed", resolve=addrinfo("100.64.0.1"), connect=spy)
    assert spy.calls == []


@pytest.mark.parametrize(
    ("path", "message", "transient"),
    [("/busy", "http 503", True), ("/limited", "http 429", True), ("/gone", "http 404", False)],
)
def test_sec03_error_statuses(
    server: LocalServer, path: str, message: str, transient: bool
) -> None:
    with pytest.raises(FetchError) as raised:
        server.fetch(path)

    assert (str(raised.value), raised.value.transient) == (message, transient)


def test_sec03_the_request_names_the_host_and_asks_for_identity(spy: ConnectSpy) -> None:
    requests: list[bytes] = []

    def connect(ip: str, port: int, timeout: float) -> socket.socket:
        ours, theirs = socket.socketpair()
        theirs.sendall(OK_RESPONSE)

        def read() -> None:
            requests.append(theirs.recv(65536))
            theirs.close()

        threading.Thread(target=read, daemon=True).start()
        return ours

    fetch("http://news.example/a?b=1", resolve=addrinfo(PUBLIC), connect=connect)

    deadline = time.monotonic() + 2
    while not requests and time.monotonic() < deadline:
        time.sleep(0.01)
    [request] = requests
    head = request.decode("latin-1")
    assert head.startswith("GET /a?b=1 HTTP/1.1\r\n")
    assert "\r\nHost: news.example\r\n" in head
    assert "\r\nAccept-Encoding: identity\r\n" in head
    assert "LearnToUnlockBot" in head


def test_sec03_the_deadline_covers_the_tls_handshake() -> None:
    """A listener that accepts and never answers the TLS ClientHello."""
    listener = socket.create_server(("127.0.0.1", 0))
    port = listener.getsockname()[1]
    accepted: list[socket.socket] = []

    def accept() -> None:
        conn, _ = listener.accept()
        accepted.append(conn)

    threading.Thread(target=accept, daemon=True).start()
    started = time.monotonic()
    try:
        with pytest.raises(FetchError) as raised:
            fetch(
                "https://127.0.0.1/",
                resolve=local_resolve,
                connect=lambda ip, _port, timeout: socket.create_connection(
                    (ip, port), timeout=timeout
                ),
                policy=lambda ip: str(ip) != "127.0.0.1",
                limits=Limits(total_s=1.0),
            )
    finally:
        for conn in accepted:
            conn.close()
        listener.close()

    assert (str(raised.value), raised.value.transient) == ("timeout", True)
    assert time.monotonic() - started < 3
