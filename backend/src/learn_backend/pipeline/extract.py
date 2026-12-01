"""HTML → article text (stdlib only, FR-13, design §4).

Drops scripts, styles, navigation, headers, footers, asides and forms; keeps
only the `<article>` text when there is one (else `<main>`, else the body);
block elements become paragraph breaks and whitespace is collapsed. The title
is `og:title`, else `<title>`. The result is untrusted data for the model.
"""

import re
from collections import Counter
from dataclasses import dataclass
from html.parser import HTMLParser

MIN_TEXT_CHARS = 200
MAX_MODEL_CHARS = 20_000
MAX_TITLE_CHARS = 300

SKIP_TAGS = frozenset(
    {"script", "style", "noscript", "svg", "template", "nav", "header", "footer", "aside", "form"}
)
BLOCK_TAGS = frozenset(
    {
        "address", "article", "blockquote", "br", "dd", "details", "div", "dl", "dt",
        "figcaption", "figure", "h1", "h2", "h3", "h4", "h5", "h6", "hr", "li", "main",
        "ol", "p", "pre", "section", "summary", "table", "td", "th", "tr", "ul",
    }
)  # fmt: skip
_BREAK = "\x00"
_WHITESPACE_RE = re.compile(r"\s+")
_CHARSET_RE = re.compile(r"charset\s*=\s*[\"']?([A-Za-z0-9_.:-]+)", re.IGNORECASE)
_META_CHARSET_RE = re.compile(rb"<meta[^>]+charset\s*=\s*[\"']?([A-Za-z0-9_.:-]+)", re.IGNORECASE)


@dataclass(frozen=True)
class Extracted:
    title: str | None
    text: str

    @property
    def chars(self) -> int:
        return len(self.text)


class _Parser(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.skipping: Counter[str] = Counter()
        self.depth: Counter[str] = Counter()  # open article / main elements
        self.parts: dict[str, list[str]] = {"article": [], "main": [], "body": []}
        self.in_title = False
        self.title_parts: list[str] = []
        self.og_title: str | None = None

    def _emit(self, text: str) -> None:
        self.parts["body"].append(text)
        for container in ("article", "main"):
            if self.depth[container]:
                self.parts[container].append(text)

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        if tag == "meta":
            values = dict(attrs)
            if (values.get("property") or values.get("name") or "").lower() == "og:title":
                self.og_title = values.get("content") or self.og_title
            return
        if tag == "title":
            self.in_title = True
            return
        if tag in SKIP_TAGS:
            self.skipping[tag] += 1
            return
        if tag in ("article", "main"):
            self.depth[tag] += 1
        if tag in BLOCK_TAGS:
            self._emit(_BREAK)

    def handle_startendtag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        if tag == "meta":
            self.handle_starttag(tag, attrs)
        elif tag in BLOCK_TAGS and tag not in ("article", "main"):
            self._emit(_BREAK)

    def handle_endtag(self, tag: str) -> None:
        if tag == "title":
            self.in_title = False
            return
        if tag in SKIP_TAGS:
            if self.skipping[tag]:
                self.skipping[tag] -= 1
            return
        if tag in BLOCK_TAGS:
            self._emit(_BREAK)
        if tag in ("article", "main") and self.depth[tag]:
            self.depth[tag] -= 1

    def handle_data(self, data: str) -> None:
        if self.in_title:
            self.title_parts.append(data)
        elif not any(self.skipping.values()):
            self._emit(data)


def _paragraphs(parts: list[str]) -> str:
    paragraphs = (_WHITESPACE_RE.sub(" ", chunk).strip() for chunk in "".join(parts).split(_BREAK))
    return "\n\n".join(p for p in paragraphs if p)


def _clean_title(title: str | None) -> str | None:
    if title is None:
        return None
    cleaned = _WHITESPACE_RE.sub(" ", title).strip()[:MAX_TITLE_CHARS].strip()
    return cleaned or None


def _decode(body: bytes, content_type: str) -> str:
    match = _CHARSET_RE.search(content_type) or _META_CHARSET_RE.search(body[:4096])
    charset = match.group(1) if match else "utf-8"
    if isinstance(charset, bytes):
        charset = charset.decode("ascii", "replace")
    try:
        return body.decode(charset, errors="replace")
    except (LookupError, UnicodeError, ValueError):
        # Unknown names ("undefined"), codecs that are not text encodings or that
        # raise despite errors="replace" ("idna"): fall back, never fail the item.
        return body.decode("utf-8", errors="replace")


def html_to_text(body: bytes | str, content_type: str = "text/html") -> Extracted:
    """Title and article text of a fetched page; `text/plain` bodies are taken as is."""
    media_type = content_type.split(";", 1)[0].strip().lower()
    html = body if isinstance(body, str) else _decode(body, content_type)
    # Postgres text cannot hold NUL, and NUL marks paragraph breaks below.
    html = html.replace("\x00", " ")
    if media_type == "text/plain":
        return Extracted(title=None, text=html.strip())

    parser = _Parser()
    parser.feed(html)
    parser.close()
    for container in ("article", "main", "body"):
        text = _paragraphs(parser.parts[container])
        if text:
            break
    title = _clean_title(parser.og_title) or _clean_title("".join(parser.title_parts))
    return Extracted(title=title, text=text)
