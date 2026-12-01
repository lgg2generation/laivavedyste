"""FR-20: the worker syncs sources.json and polls due sources before the item loop."""

import json
import logging
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from learn_backend.models import IngestItem, IngestOrigin, IngestStatus, Source, SourceKind
from learn_backend.pipeline.fetch import FetchError
from learn_backend.pipeline.process import PipelineSettings, run_once
from learn_backend.pipeline.sources import poll_due_sources, sync_sources
from pipelinehelpers import (
    FEED_FIXTURES,
    NOW,
    FakeFeedFetch,
    FakeFetch,
    add_item,
    add_source,
    feed,
    provider,
    reply,
    rss_feed,
    score,
)


def _items(session: Session, source: Source | None = None) -> list[IngestItem]:
    query = select(IngestItem).order_by(IngestItem.created_at, IngestItem.canonical_url)
    if source is not None:
        query = query.where(IngestItem.source_id == source.id)
    return list(session.scalars(query))


def _write(path: Path, sources: list[dict]) -> Path:
    path.write_text(json.dumps({"sources": sources}), encoding="utf-8")
    return path


def test_fr20_hacker_news_keyword_filter(db_session: Session) -> None:
    hn = add_source(
        db_session,
        "hn-front",
        kind=SourceKind.hn,
        url="https://hn.algolia.com/api/v1/search?tags=front_page",
        keywords=["llm", "mcp"],
    )
    body = (FEED_FIXTURES / "hn.json").read_bytes()
    fetch = FakeFeedFetch({hn.url: feed(body, "application/json; charset=utf-8")})

    report = poll_due_sources(db_session, fetch, NOW)

    assert fetch.calls == [(hn.url, "feed")]
    items = _items(db_session, hn)
    assert sorted(item.canonical_url for item in items) == [
        "https://news.ycombinator.com/item?id=4002",
        "https://router.example.com/",
    ]
    assert all(item.origin == IngestOrigin.source for item in items)
    assert all(item.status == IngestStatus.new for item in items)
    assert report.queued == 2
    assert db_session.scalar(select(func.count()).select_from(IngestItem)) == 2


CLOCK = datetime(2026, 12, 1, 12, 0, tzinfo=UTC)  # the scenarios' clock


def _posts(ages_h: list[float | None], prefix: str = "p") -> list[tuple[str, str, datetime | None]]:
    return [
        (
            f"https://blog.example.com/{prefix}{n}",
            f"Post {prefix}{n}",
            None if age is None else CLOCK - timedelta(hours=age),
        )
        for n, age in enumerate(ages_h)
    ]


def _urls(session: Session, source: Source) -> list[str]:
    return sorted(item.canonical_url for item in _items(session, source))


def test_fr20_first_poll_takes_only_recent_entries_at_most_10(db_session: Session) -> None:
    source = add_source(db_session, "blog")
    # 30 entries, 11 hours apart: the newest 15 are after 2026-11-24T12:00Z.
    entries = _posts([11 * n + 4 for n in range(30)])
    assert sum(published > CLOCK - timedelta(days=7) for _, _, published in entries) == 15
    fetch = FakeFeedFetch({source.url: feed(rss_feed(entries[::-1], summary="Short summary"))})

    poll_due_sources(db_session, fetch, CLOCK)

    assert _urls(db_session, source) == sorted(f"https://blog.example.com/p{n}" for n in range(10))
    items = _items(db_session, source)
    assert {item.title for item in items} == {f"Post p{n}" for n in range(10)}
    assert {item.feed_summary for item in items} == {"Short summary"}
    db_session.refresh(source)
    assert source.last_polled_at == CLOCK
    assert (source.last_error, source.consecutive_failures) == (None, 0)


def test_fr20_first_poll_leaves_out_old_and_undated_entries(db_session: Session) -> None:
    source = add_source(db_session, "blog")
    entries = _posts([1, 20, 100, 160] + [170 + 24 * n for n in range(26)] + [None])

    poll_due_sources(db_session, FakeFeedFetch({source.url: feed(rss_feed(entries))}), CLOCK)

    assert _urls(db_session, source) == sorted(f"https://blog.example.com/p{n}" for n in range(4))


def test_fr20_second_poll_queues_no_entry_older_than_the_first_polls_window(
    db_session: Session,
) -> None:
    source = add_source(db_session, "blog")
    first = _posts([2, 50], "a")
    fetch = FakeFeedFetch({source.url: feed(rss_feed(first))})
    poll_due_sources(db_session, fetch, CLOCK)
    # Six hours later the feed also carries an entry first published 10 days ago (never
    # seen: it was outside the first poll's window), one just inside the 1-day grace,
    # one just outside it, a new one and an undated one.
    later = CLOCK + timedelta(hours=6)
    second = [
        *first,
        *_posts([24 * 10, 23, 25, -4, None], "b"),
    ]
    fetch.feeds[source.url] = feed(rss_feed(second))

    poll_due_sources(db_session, fetch, later)

    assert _urls(db_session, source) == sorted(
        f"https://blog.example.com/{slug}" for slug in ("a0", "a1", "b1", "b3", "b4")
    )
    db_session.refresh(source)
    assert source.last_polled_at == later


def test_fr20_already_queued_urls_are_not_queued_again(db_session: Session) -> None:
    existing = add_item(db_session, "https://example.com/post")
    source = add_source(db_session, "blog")
    entry = ("https://example.com/post/?utm_source=rss", "Same post", NOW - timedelta(hours=1))
    fetch = FakeFeedFetch({source.url: feed(rss_feed([entry]))})

    report = poll_due_sources(db_session, fetch, NOW)

    assert report.queued == 0
    assert [item.id for item in _items(db_session)] == [existing.id]
    db_session.refresh(existing)
    assert existing.origin == IngestOrigin.webhook
    assert existing.source_id is None


def test_fr20_sources_are_polled_only_when_due(db_session: Session) -> None:
    a = add_source(db_session, "a", poll_interval_hours=6, last_polled_at=NOW - timedelta(hours=5))
    b = add_source(
        db_session, "b", poll_interval_hours=24, last_polled_at=NOW - timedelta(hours=25)
    )
    c = add_source(db_session, "c", enabled=False)
    fetch = FakeFeedFetch({b.url: feed(rss_feed([]))})

    poll_due_sources(db_session, fetch, NOW)

    assert fetch.urls == [b.url]
    db_session.refresh(a)
    db_session.refresh(c)
    assert a.last_polled_at == NOW - timedelta(hours=5)
    assert c.last_polled_at is None


def test_fr20_a_failing_source_does_not_stop_the_run(db_session: Session) -> None:
    a = add_source(db_session, "a")
    b = add_source(db_session, "b")
    entry = ("https://b.example.com/post", "B post", NOW - timedelta(hours=2))
    feeds = FakeFeedFetch(
        {a.url: FetchError("http 503", transient=True), b.url: feed(rss_feed([entry]))}
    )
    fake = provider(reply(score(3, "meh")))

    report = run_once(
        db_session,
        provider=fake,
        fetch=FakeFetch(),
        settings=PipelineSettings(),
        now=NOW,
        feed_fetch=feeds,
    )

    db_session.refresh(a)
    assert (a.last_error, a.consecutive_failures, a.last_polled_at) == ("http 503", 1, NOW)
    [queued] = _items(db_session, b)
    assert queued.canonical_url == "https://b.example.com/post"
    # The item loop of the same run processed the new entry.
    assert report.item_ids == [queued.id]
    db_session.refresh(queued)
    assert (queued.status, queued.relevance) == (IngestStatus.skipped, 3)


def test_fr20_a_broken_feed_is_recorded_on_the_source(db_session: Session) -> None:
    a = add_source(db_session, "a", consecutive_failures=2)
    fetch = FakeFeedFetch({a.url: feed(b"<!DOCTYPE x [<!ENTITY y 'z'>]><rss/>", "text/xml")})

    report = poll_due_sources(db_session, fetch, NOW)

    db_session.refresh(a)
    assert (a.last_error, a.consecutive_failures) == ("feed rejected: doctype", 3)
    assert report.failed == 1


def test_fr20_the_sources_file_is_synced(db_session: Session, tmp_path: Path) -> None:
    a = add_source(db_session, "a", url="https://a.example.com/old.xml")
    b = add_source(db_session, "b")
    b_item = add_item(
        db_session, "https://b.example.com/1", origin=IngestOrigin.source, source_id=b.id
    )
    path = _write(
        tmp_path / "sources.json",
        [
            {"slug": "a", "kind": "feed", "url": "https://a.example.com/new.xml"},
            {"slug": "c", "kind": "arxiv", "url": "https://c.example.com/q", "keywords": ["agent"]},
        ],
    )

    assert sync_sources(db_session, path) is True

    rows = {s.slug: s for s in db_session.scalars(select(Source))}
    assert rows["a"].id == a.id
    assert rows["a"].url == "https://a.example.com/new.xml"
    assert rows["c"].enabled is True
    assert rows["c"].kind == SourceKind.arxiv
    assert rows["c"].keywords == ["agent"]
    assert rows["b"].enabled is False
    db_session.refresh(b_item)
    assert b_item.source_id == b.id


def test_fr20_a_new_url_or_kind_resets_the_polling_state(
    db_session: Session, tmp_path: Path
) -> None:
    polled = {"last_polled_at": NOW, "last_error": "http 404", "consecutive_failures": 3}
    add_source(db_session, "moved", url="https://a.example/old.xml", **polled)
    add_source(db_session, "rekind", url="https://b.example/q", **polled)
    add_source(db_session, "same", url="https://c.example/feed.xml", **polled)
    path = _write(
        tmp_path / "sources.json",
        [
            {"slug": "moved", "kind": "feed", "url": "https://a.example/new.xml"},
            {"slug": "rekind", "kind": "arxiv", "url": "https://b.example/q", "keywords": ["x"]},
            {"slug": "same", "kind": "feed", "url": "https://c.example/feed.xml"},
        ],
    )

    sync_sources(db_session, path)

    rows = {s.slug: s for s in db_session.scalars(select(Source))}
    for slug in ("moved", "rekind"):
        assert (rows[slug].last_polled_at, rows[slug].last_error) == (None, None)
        assert rows[slug].consecutive_failures == 0
    assert (rows["same"].last_polled_at, rows["same"].consecutive_failures) == (NOW, 3)


def test_fr20_a_source_back_in_the_file_is_enabled_again(
    db_session: Session, tmp_path: Path
) -> None:
    add_source(db_session, "a", enabled=False)
    path = _write(tmp_path / "s.json", [{"slug": "a", "kind": "feed", "url": "https://a.example"}])

    sync_sources(db_session, path)

    assert db_session.scalar(select(Source.enabled).where(Source.slug == "a")) is True


def test_fr20_an_invalid_sources_file_does_not_stop_the_run(
    db_session: Session, tmp_path: Path, caplog: pytest.LogCaptureFixture
) -> None:
    a = add_source(
        db_session,
        "a",
        url="https://a.example.com/feed.xml",
        last_polled_at=NOW - timedelta(hours=1),
    )
    path = _write(
        tmp_path / "sources.json",
        [
            {"slug": "a", "kind": "feed", "url": "https://a.example.com/changed.xml"},
            {"slug": "a", "kind": "feed", "url": "https://a.example.com/twice.xml"},
        ],
    )
    add_source(db_session, "test-feed", last_polled_at=NOW - timedelta(hours=1))
    item = add_item(db_session, "https://example.com/queued", origin=IngestOrigin.source)
    caplog.set_level(logging.ERROR, logger="learn_backend.pipeline.sources")

    report = run_once(
        db_session,
        provider=provider(reply(score(3, "meh"))),
        fetch=FakeFetch(),
        settings=PipelineSettings(),
        now=NOW,
        feed_fetch=FakeFeedFetch(),
        sources_path=path,
    )

    db_session.refresh(a)
    assert (a.url, a.enabled, a.last_polled_at) == (
        "https://a.example.com/feed.xml",
        True,
        NOW - timedelta(hours=1),
    )
    assert any(
        "sources.json" in r.getMessage() and "duplicate slug" in r.getMessage()
        for r in caplog.records
    )
    assert report.item_ids == [item.id]
    db_session.refresh(item)
    assert (item.status, item.relevance) == (IngestStatus.skipped, 3)
