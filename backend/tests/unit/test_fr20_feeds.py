"""FR-20: feeds are parsed into entries; XML with a doctype or entity declaration is refused."""

from datetime import UTC, datetime
from pathlib import Path

import pytest

from learn_backend.pipeline.feeds import (
    MAX_SUMMARY_CHARS,
    FeedEntry,
    FeedError,
    keyword_match,
    parse_feed,
)

FIXTURES = Path(__file__).resolve().parent / "fixtures" / "feeds"
XML = "application/xml"


def fixture(name: str) -> bytes:
    return (FIXTURES / name).read_bytes()


def test_fr20_rss_and_atom_entries_are_parsed() -> None:
    rss = parse_feed(fixture("rss2.xml"), "application/rss+xml; charset=utf-8")
    atom = parse_feed(fixture("atom.xml"), "application/atom+xml")

    assert [e.title for e in rss] == ["Claude gets a new tool", "Second post", "Third post"]
    assert [e.url for e in rss] == [
        "https://news.example.com/posts/claude-tool",
        "https://news.example.com/posts/second?utm_source=rss",
        "https://news.example.com/posts/third",
    ]
    assert [e.published for e in rss] == [
        datetime(2026, 11, 30, 8, 15, tzinfo=UTC),
        datetime(2026, 11, 29, 18, 0, tzinfo=UTC),
        None,
    ]
    assert rss[0].summary == "The tool use API changed."
    assert rss[1].summary == "Plain summary two."
    assert rss[2].summary == ""

    assert len(atom) == 2
    assert atom[0].title == "Agents in practice"
    assert atom[0].url == "https://blog.example.com/2026/agents"  # alternate, not self
    assert atom[0].published == datetime(2026, 11, 30, 8, 0, tzinfo=UTC)
    assert atom[0].summary == "Notes on agents."
    assert atom[1].url == "https://blog.example.com/2026/retrieval"
    assert atom[1].published == datetime(2026, 11, 28, 8, 30, tzinfo=UTC)
    assert atom[1].summary == "Chunking matters."
    for entry in rss + atom:
        assert entry.published is None or entry.published.tzinfo is UTC


def test_fr20_youtube_and_arxiv_feeds() -> None:
    (video,) = parse_feed(fixture("youtube.xml"), "application/atom+xml; charset=UTF-8")
    (paper,) = parse_feed(fixture("arxiv.xml"), "application/atom+xml")

    assert video == FeedEntry(
        url="https://www.youtube.com/watch?v=abc123",
        title="Building an MCP server",
        published=datetime(2026, 11, 27, 15, 0, tzinfo=UTC),
        summary="We build an MCP server step by step.",
    )
    assert paper.url == "http://arxiv.org/abs/2611.01234v1"  # the abs page, not the pdf
    assert paper.title == "Tool Use for Small Models"
    assert paper.summary == "We study tool use."


def test_fr20_hacker_news_json() -> None:
    hits = parse_feed(fixture("hn.json"), "application/json; charset=utf-8")

    assert len(hits) == 5
    assert hits[0].url == "https://router.example.com/"
    assert hits[0].published == datetime(2026, 12, 1, 9, 0, tzinfo=UTC)
    assert hits[1].url == "https://news.ycombinator.com/item?id=4002"
    assert hits[1].summary == "Discussion of the MCP spec."


@pytest.mark.parametrize(
    "name", ["doctype_entity.xml", "doctype_entity_utf16.xml", "doctype_system.xml"]
)
def test_fr20_entity_declarations_are_refused(name: str) -> None:
    body = fixture(name)

    with pytest.raises(FeedError) as raised:
        parse_feed(body, XML)

    assert str(raised.value) == "feed rejected: doctype"


def test_fr20_the_utf16_fixture_really_hides_the_doctype_from_a_byte_search() -> None:
    body = fixture("doctype_entity_utf16.xml")

    assert body.startswith(b"\xff\xfe")
    assert b"DOCTYPE" not in body
    assert "DOCTYPE" in body.decode("utf-16")


def test_fr20_a_billion_laughs_body_is_refused_before_expansion() -> None:
    body = (
        b'<?xml version="1.0"?><!DOCTYPE z [<!ENTITY a "aaaaaaaaaa">'
        + b"".join(
            f'<!ENTITY {chr(98 + i)} "{("&" + chr(97 + i) + ";") * 10}">'.encode() for i in range(9)
        )
        + b']><rss version="2.0"><channel><item><title>&j;</title>'
        b"<link>https://example.com/</link></item></channel></rss>"
    )

    with pytest.raises(FeedError, match="feed rejected: doctype"):
        parse_feed(body, XML)


@pytest.mark.parametrize(
    ("body", "content_type"),
    [
        (b"<rss><channel><item>", XML),
        (b"<html><body>not a feed</body></html>", "text/xml"),
        (b"{not json", "application/json"),
        (b'{"hits": "nope"}', "application/json"),
        (b"<x>&undefined;</x>", XML),
    ],
)
def test_fr20_malformed_feeds_raise_feed_error(body: bytes, content_type: str) -> None:
    with pytest.raises(FeedError):
        parse_feed(body, content_type)


def test_fr20_summaries_are_capped() -> None:
    long = "word " * 3000
    body = (
        '<rss version="2.0"><channel><item><title>t</title><link>https://example.com/</link>'
        f"<description>{long}</description></item></channel></rss>"
    ).encode()

    (entry,) = parse_feed(body, XML)

    assert len(entry.summary) <= MAX_SUMMARY_CHARS


def _entry(title: str, summary: str = "") -> FeedEntry:
    return FeedEntry(url="https://example.com/", title=title, published=None, summary=summary)


def test_fr20_keyword_matching_on_title_and_summary() -> None:
    keywords = ["llm", "Tool Use"]

    assert keyword_match(_entry("A tiny LLM router"), keywords)
    assert keyword_match(_entry("Weekly notes", "all about TOOL USE today"), keywords)
    assert not keyword_match(_entry("Gardening", "tomatoes"), keywords)
    assert keyword_match(_entry("Gardening", "tomatoes"), [])
