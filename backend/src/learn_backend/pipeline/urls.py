"""Canonical URLs: one queue row per article (stdlib only, FR-14, design §5).

Lowercase scheme and host, IDNA host, no default port, no user info, no
fragment, no tracking parameters, sorted query, `//` collapsed in the path,
no trailing slash except the root. `http` and `https` stay distinct.
"""

import re
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

_TRACKING = frozenset({"fbclid", "gclid", "mc_cid", "mc_eid", "ref", "ref_src"})
_DEFAULT_PORTS = {"http": 80, "https": 443}
_SLASHES_RE = re.compile(r"/{2,}")


def _tracking(name: str, value: str) -> bool:
    lowered = name.lower()
    return (
        lowered.startswith("utm_")
        or lowered in _TRACKING
        or (lowered == "source" and value.lower() == "rss")
    )


def _host(hostname: str) -> str:
    if ":" in hostname:  # IPv6 literal
        return f"[{hostname}]"
    try:
        return hostname.encode("idna").decode("ascii")
    except UnicodeError:
        raise ValueError("host is not a valid domain name") from None


def canonical_url(url: str) -> str:
    """The canonical form of an http(s) URL. Raises ValueError for anything else."""
    parts = urlsplit(url.strip())
    scheme = parts.scheme.lower()
    if scheme not in _DEFAULT_PORTS:
        raise ValueError("url must be http or https")
    hostname = parts.hostname
    if not hostname:
        raise ValueError("url has no host")
    port = parts.port  # raises ValueError for a malformed port
    netloc = _host(hostname.lower())
    if port is not None and port != _DEFAULT_PORTS[scheme]:
        netloc = f"{netloc}:{port}"

    path = _SLASHES_RE.sub("/", parts.path) or "/"
    if len(path) > 1:
        path = path.rstrip("/") or "/"

    query = sorted(
        (name, value)
        for name, value in parse_qsl(parts.query, keep_blank_values=True)
        if not _tracking(name, value)
    )
    return urlunsplit((scheme, netloc, path, urlencode(query), ""))
