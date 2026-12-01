"""Feed parsing for news sources (stdlib only, FR-20, design §3).

`parse_feed` reads RSS 2.0, Atom (also GitHub `releases.atom`, YouTube channel
feeds and arXiv's API) and the Hacker News Algolia JSON into `FeedEntry`s.

XML safety: before any element is built, an expat pre-pass refuses a document
type declaration and any entity or notation declaration. Expat detects the
encoding itself (byte-order mark, XML declaration), so a UTF-16 body cannot hide a
doctype from the check. Without a DTD there are no custom entities to expand and
no external entities to load. Only after the pre-pass does ElementTree parse.

Everything returned is untrusted data: titles and summaries go to the model only
inside data blocks (SEC-01), links only through the safe fetcher (SEC-03).
"""

import json
import re
import xml.parsers.expat
from dataclasses import dataclass
from datetime import UTC, datetime
from email.utils import parsedate_to_datetime
from typing import NoReturn
from urllib.parse import urlsplit
from xml.etree import ElementTree

from learn_backend.pipeline.extract import BLOCK_TAGS, MAX_TITLE_CHARS, html_to_text

MAX_SUMMARY_CHARS = 5_000
HN_ITEM_URL = "https://news.ycombinator.com/item?id={}"

_ATOM = "{http://www.w3.org/2005/Atom}"
_MEDIA = "{http://search.yahoo.com/mrss/}"
_WHITESPACE_RE = re.compile(r"\s+")
_HN_ID_RE = re.compile(r"[0-9]{1,12}")


class FeedError(Exception):
    """The body is not a feed we accept."""


@dataclass(frozen=True)
class FeedEntry:
    url: str
    title: str
    published: datetime | None  # aware, UTC
    summary: str  # tags stripped, at most MAX_SUMMARY_CHARS


def _refuse_declarations(body: bytes) -> None:
    """Expat pre-pass: raise FeedError on any doctype, entity or notation declaration."""

    def refuse(*_: object) -> NoReturn:
        raise FeedError("feed rejected: doctype")

    parser = xml.parsers.expat.ParserCreate()
    parser.StartDoctypeDeclHandler = refuse
    parser.EntityDeclHandler = refuse
    parser.UnparsedEntityDeclHandler = refuse
    parser.NotationDeclHandler = refuse
    parser.ExternalEntityRefHandler = refuse
    parser.SetParamEntityParsing(xml.parsers.expat.XML_PARAM_ENTITY_PARSING_NEVER)
    try:
        parser.Parse(body, True)
    except xml.parsers.expat.ExpatError as exc:
        raise FeedError(f"feed invalid: {xml.parsers.expat.errors.messages[exc.code]}") from None


def _plain(text: str | None, limit: int) -> str:
    return _WHITESPACE_RE.sub(" ", text or "").strip()[:limit].strip()


def _strip_tags(html: str | None, limit: int) -> str:
    if not html:
        return ""
    text = html_to_text(html, "text/html").text
    return _plain(text, limit)


def _http_url(raw: str | None) -> str | None:
    url = (raw or "").strip()
    try:
        parts = urlsplit(url)
    except ValueError:
        return None
    if parts.scheme.lower() not in ("http", "https") or not parts.netloc:
        return None
    return url


def _utc(value: datetime) -> datetime:
    if value.tzinfo is None:
        return value.replace(tzinfo=UTC)
    return value.astimezone(UTC)


def _rfc822(text: str | None) -> datetime | None:
    if not text:
        return None
    try:
        return _utc(parsedate_to_datetime(text.strip()))
    except (TypeError, ValueError, IndexError):
        return None


def _iso(text: str | None) -> datetime | None:
    if not text:
        return None
    try:
        return _utc(datetime.fromisoformat(text.strip()))
    except ValueError:
        return None


def _entry(
    url: str | None, title: str, published: datetime | None, summary: str
) -> FeedEntry | None:
    checked = _http_url(url)
    if checked is None:
        return None
    return FeedEntry(url=checked, title=title, published=published, summary=summary)


def _rss(channel: ElementTree.Element) -> list[FeedEntry]:
    entries = []
    for item in channel.iter("item"):
        entry = _entry(
            item.findtext("link"),
            _plain(item.findtext("title"), MAX_TITLE_CHARS),
            _rfc822(item.findtext("pubDate")),
            _strip_tags(item.findtext("description"), MAX_SUMMARY_CHARS),
        )
        if entry is not None:
            entries.append(entry)
    return entries


def _xhtml_text(element: ElementTree.Element) -> str:
    """Text of inline XHTML; block elements are separated by a space."""
    parts = [element.text or ""]
    for child in element:
        local = child.tag.rsplit("}", 1)[-1]
        gap = " " if local in BLOCK_TAGS else ""
        parts.extend((gap, _xhtml_text(child), gap, child.tail or ""))
    return "".join(parts)


def _atom_text(element: ElementTree.Element | None, limit: int) -> str:
    """Text of an Atom text construct: `text`, `html` (tags stripped) or `xhtml`."""
    if element is None:
        return ""
    kind = element.get("type", "text")
    if kind == "html":
        return _strip_tags(element.text, limit)
    if kind == "xhtml":
        return _plain(_xhtml_text(element), limit)
    return _plain(element.text, limit)


def _atom_link(entry: ElementTree.Element) -> str | None:
    links = entry.findall(f"{_ATOM}link")
    for link in links:
        if link.get("rel", "alternate") == "alternate":
            return link.get("href")
    return links[0].get("href") if links else None


def _atom(feed: ElementTree.Element) -> list[FeedEntry]:
    entries = []
    for element in feed.iter(f"{_ATOM}entry"):
        summary = ""
        for candidate in (
            element.find(f"{_ATOM}summary"),
            element.find(f"{_ATOM}content"),
            element.find(f"{_MEDIA}group/{_MEDIA}description"),
        ):
            summary = _atom_text(candidate, MAX_SUMMARY_CHARS)
            if summary:
                break
        entry = _entry(
            _atom_link(element),
            _atom_text(element.find(f"{_ATOM}title"), MAX_TITLE_CHARS),
            _iso(element.findtext(f"{_ATOM}published") or element.findtext(f"{_ATOM}updated")),
            summary,
        )
        if entry is not None:
            entries.append(entry)
    return entries


def _hn(body: bytes) -> list[FeedEntry]:
    try:
        data = json.loads(body)
    except (ValueError, UnicodeError):
        raise FeedError("feed invalid: json") from None
    hits = data.get("hits") if isinstance(data, dict) else None
    if not isinstance(hits, list):
        raise FeedError("feed invalid: no hits")
    entries = []
    for hit in hits:
        if not isinstance(hit, dict):
            continue
        url = hit.get("url")
        object_id = str(hit.get("objectID") or "")
        if not isinstance(url, str) or not url:
            if not _HN_ID_RE.fullmatch(object_id):
                continue
            url = HN_ITEM_URL.format(object_id)
        title = hit.get("title")
        created = hit.get("created_at")
        text = hit.get("story_text")
        entry = _entry(
            url,
            _plain(title if isinstance(title, str) else "", MAX_TITLE_CHARS),
            _iso(created if isinstance(created, str) else None),
            _strip_tags(text if isinstance(text, str) else None, MAX_SUMMARY_CHARS),
        )
        if entry is not None:
            entries.append(entry)
    return entries


def parse_feed(body: bytes, content_type: str) -> list[FeedEntry]:
    """Entries of an RSS 2.0 / Atom document or a Hacker News Algolia JSON reply,
    in document order. Entries without an http(s) link are left out.
    Raises FeedError for anything else, and for XML with any declaration."""
    media_type = content_type.split(";", 1)[0].strip().lower()
    if media_type == "application/json" or body.lstrip()[:1] == b"{":
        return _hn(body)
    _refuse_declarations(body)
    try:
        root = ElementTree.fromstring(body)  # noqa: S314 - declarations refused above
    except ElementTree.ParseError:
        raise FeedError("feed invalid: xml") from None
    if root.tag == "rss":
        channel = root.find("channel")
        if channel is None:
            raise FeedError("feed invalid: rss without channel")
        return _rss(channel)
    if root.tag == f"{_ATOM}feed":
        return _atom(root)
    raise FeedError("feed invalid: not rss or atom")


def keyword_match(entry: FeedEntry, keywords: list[str]) -> bool:
    """True when there are no keywords or one occurs in the title or summary
    (case-insensitive substring)."""
    if not keywords:
        return True
    haystack = f"{entry.title}\n{entry.summary}".lower()
    return any(keyword.lower() in haystack for keyword in keywords)
