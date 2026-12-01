"""Fakes and builders for pipeline tests (import as `from pipelinehelpers import ...`).

Nothing here opens a socket or calls a provider: `FakeFetch` serves fixture
pages from memory and `FakeProvider` (learn_backend.llm.fake) answers from a script.
"""

import itertools
from datetime import UTC, datetime, timedelta
from typing import Any

from sqlalchemy import select
from sqlalchemy.orm import Session

from drafthelpers import words
from learn_backend.llm import Provider, Usage
from learn_backend.llm.fake import FakeProvider, FakeReply, Script
from learn_backend.models import IngestItem, IngestOrigin, Source, SourceKind, Topic, TopicKind
from learn_backend.pipeline.fetch import Fetched, FetchError
from learn_backend.pipeline.process import PipelineSettings, RunReport, run_once
from learn_backend.pipeline.urls import canonical_url

NOW = datetime(2026, 12, 1, 18, 0, tzinfo=UTC)
_clock = itertools.count()


def article_html(text: str | None = None, title: str = "Big news") -> bytes:
    """A page whose <article> holds `text` (default: 600 words in two paragraphs)."""
    if text is None:
        text = words(300) + "</p><p>" + words(300)
    return (
        f"<html><head><title>{title}</title></head><body>"
        f"<nav>Site navigation</nav><article><p>{text}</p></article>"
        "<footer>Footer</footer></body></html>"
    ).encode()


def page(html: bytes, url: str = "https://example.com/") -> Fetched:
    return Fetched(final_url=url, status=200, content_type="text/html; charset=utf-8", body=html)


class FakeFetch:
    """Serves pages per URL; records every URL asked for.

    Without `pages` or `default`, every URL gets its own 600-word article (distinct
    text, so items never count as duplicates of each other).
    """

    def __init__(
        self,
        pages: dict[str, Fetched | FetchError] | None = None,
        default: Fetched | FetchError | None = None,
    ) -> None:
        self.pages = pages or {}
        self.default = default
        self.calls: list[str] = []

    def __call__(self, url: str) -> Fetched:
        self.calls.append(url)
        answer = self.pages.get(url, self.default)
        if answer is None:
            if self.pages:
                raise AssertionError(f"FakeFetch has no page for {url}")
            answer = page(article_html(words(300, url) + "</p><p>" + words(300)), url)
        if isinstance(answer, FetchError):
            raise answer
        return answer


def score(relevance: int = 8, reason: str = "MCP spec change", topic: str = "news") -> dict:
    return {"relevance": relevance, "reason": reason, "topic": topic}


def reply(data: dict[str, Any], usage: tuple[int, int] = (0, 0)) -> FakeReply:
    return FakeReply(data, Usage(*usage))


def add_topic(session: Session, slug: str = "phase-1", kind: TopicKind = TopicKind.phase) -> Topic:
    topic = Topic(slug=slug, name=slug.title(), kind=kind)
    session.add(topic)
    session.commit()
    return topic


def add_source(
    session: Session,
    slug: str = "test-feed",
    *,
    kind: SourceKind = SourceKind.feed,
    url: str | None = None,
    **fields: Any,
) -> Source:
    """The source with `slug`, created (and committed) when it does not exist yet."""
    existing = session.scalar(select(Source).where(Source.slug == slug))
    if existing is not None:
        return existing
    source = Source(slug=slug, kind=kind, url=url or f"https://{slug}.example.com/feed", **fields)
    session.add(source)
    session.commit()
    return source


def add_item(
    session: Session,
    url: str = "https://example.com/mcp",
    *,
    origin: IngestOrigin = IngestOrigin.webhook,
    created_at: datetime | None = None,
    **fields: Any,
) -> IngestItem:
    """An item with a distinct, increasing created_at unless one is given. An item with
    origin `source` and no `source_id` gets the `test-feed` source (FR-20's check)."""
    if origin == IngestOrigin.source and "source_id" not in fields:
        fields["source_id"] = add_source(session).id
    if created_at is None:
        created_at = datetime(2026, 12, 1, 8, tzinfo=UTC) + timedelta(minutes=next(_clock))
    item = IngestItem(
        origin=origin,
        url=url,
        canonical_url=canonical_url(url),
        created_at=created_at,
        **fields,
    )
    session.add(item)
    session.commit()
    return item


def run_once_with(
    session: Session, provider: Provider, fetch: FakeFetch, **settings: int
) -> RunReport:
    return run_once(
        session, provider=provider, fetch=fetch, settings=PipelineSettings(**settings), now=NOW
    )


def run(
    session: Session,
    provider: FakeProvider,
    fetch: FakeFetch | None = None,
    now: datetime = NOW,
    **settings: int,
) -> RunReport:
    return run_once(
        session,
        provider=provider,
        fetch=fetch or FakeFetch(),
        settings=PipelineSettings(**settings),
        now=now,
    )


def provider(*replies: Script) -> FakeProvider:
    return FakeProvider(list(replies))
