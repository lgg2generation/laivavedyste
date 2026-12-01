"""News sources: sync backend/sources.json into `sources`, poll due sources (FR-20).

Both run at the start of a pipeline run, under the run lock, before the item
loop (pipeline.process.run_once), and neither can stop the run: an invalid file
leaves the table as it was, and a failing source records its error and the run
goes on with the next one.

Feeds are fetched with the safe fetcher in feed mode (SEC-03) and parsed with
pipeline.feeds (which refuses XML declarations). New entries are queued as
`ingest_items` with origin `source`; their titles and summaries are untrusted
data and reach the model only inside data blocks (SEC-01). No transaction is
open while a feed is fetched.
"""

import logging
import uuid
from collections.abc import Sequence
from dataclasses import dataclass
from datetime import datetime, timedelta
from pathlib import Path
from typing import Protocol

from sqlalchemy import select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.orm import Session

from learn_backend.content_rules import MAX_URL_LENGTH
from learn_backend.models import IngestItem, IngestOrigin, IngestStatus, Source, SourceKind
from learn_backend.pipeline.feeds import FeedEntry, FeedError, keyword_match, parse_feed
from learn_backend.pipeline.fetch import Fetched, FetchError, FetchMode
from learn_backend.pipeline.sources_file import DEFAULT_PATH, SourceSpec, load_sources
from learn_backend.pipeline.urls import canonical_url

log = logging.getLogger("learn_backend.pipeline.sources")

MAX_PER_POLL = 10
FIRST_POLL_WINDOW = timedelta(days=7)
# Later polls take entries published up to a day before the previous poll: feeds
# often publish with a delay, and older entries were either seen or are old news.
LATER_POLL_GRACE = timedelta(days=1)
MAX_ERROR = 500


class FeedFetch(Protocol):
    def __call__(self, url: str, *, mode: FetchMode) -> Fetched: ...


@dataclass
class PollReport:
    polled: int = 0
    failed: int = 0
    queued: int = 0


def apply_specs(session: Session, specs: Sequence[SourceSpec]) -> None:
    """Create or update a row per spec (by slug) and disable every row not listed.
    Rows are never deleted: their items keep `source_id`."""
    rows = {source.slug: source for source in session.scalars(select(Source))}
    listed = set()
    for spec in specs:
        listed.add(spec.slug)
        row = rows.get(spec.slug)
        if row is None:
            row = Source(slug=spec.slug)
            session.add(row)
        kind = SourceKind(spec.kind)
        if row.id is not None and (row.url != spec.url or row.kind != kind):
            # Another feed: poll it as new (7-day window), forget the old feed's errors.
            row.last_polled_at = None
            row.last_error = None
            row.consecutive_failures = 0
            row.etag = None
            row.last_modified = None
        row.kind = kind
        row.url = spec.url
        row.keywords = list(spec.keywords)
        row.topic_hint = spec.topic_hint
        row.poll_interval_hours = spec.poll_interval_hours
        row.enabled = True
    for slug, row in rows.items():
        if slug not in listed:
            row.enabled = False
    session.commit()


def sync_sources(session: Session, path: Path | str = DEFAULT_PATH) -> bool:
    """Sync the sources file into the table. On any error in the file, log each error
    and leave the table untouched. True when the table was synced."""
    specs, errors = load_sources(path)
    if errors:
        for error in errors:
            log.error("%s: %s", path, error)
        log.error("%s is invalid; the sources table was left unchanged", path)
        return False
    apply_specs(session, specs)
    return True


def _due(source: Source, now: datetime) -> bool:
    if source.last_polled_at is None:
        return True
    return source.last_polled_at + timedelta(hours=source.poll_interval_hours) <= now


def select_entries(
    entries: Sequence[FeedEntry],
    keywords: Sequence[str],
    *,
    last_polled_at: datetime | None,
    now: datetime,
) -> list[FeedEntry]:
    """Entries to queue: matching a keyword (if any); on a first poll only those from
    the last 7 days (undated entries left out); on later polls none published before
    the previous poll minus a day (undated entries kept); newest first, at most
    MAX_PER_POLL."""
    chosen = [e for e in entries if keyword_match(e, list(keywords))]
    if last_polled_at is None:
        since = now - FIRST_POLL_WINDOW
        chosen = [e for e in chosen if e.published is not None and e.published > since]
    else:
        since = last_polled_at - LATER_POLL_GRACE
        chosen = [e for e in chosen if e.published is None or e.published >= since]
    # Dated entries first, newest first; undated ones after, in feed order.
    ordered = sorted(
        chosen, key=lambda e: (e.published is not None, e.published or now), reverse=True
    )
    return ordered[:MAX_PER_POLL]


def _queue(session: Session, source_id: uuid.UUID, entries: Sequence[FeedEntry]) -> int:
    queued = 0
    for entry in entries:
        if len(entry.url) > MAX_URL_LENGTH:
            continue
        try:
            canonical = canonical_url(entry.url)
        except ValueError:
            continue
        inserted = session.scalar(
            insert(IngestItem)
            .values(
                origin=IngestOrigin.source,
                source_id=source_id,
                url=entry.url,
                canonical_url=canonical,
                title=entry.title or None,
                feed_summary=entry.summary or None,
                status=IngestStatus.new,
            )
            .on_conflict_do_nothing(index_elements=["canonical_url"])
            .returning(IngestItem.id)
        )
        # RETURNING yields a row only when the insert happened (rowcount is not
        # reliable for ORM-enabled inserts).
        queued += inserted is not None
    return queued


def _poll_one(session: Session, source: Source, fetch: FeedFetch, now: datetime) -> int:
    """Fetch, parse and queue one source; raises FetchError/FeedError on failure."""
    url, keywords, last_polled_at = source.url, list(source.keywords), source.last_polled_at
    session.commit()  # no transaction open during the fetch
    fetched = fetch(url, mode="feed")
    entries = parse_feed(fetched.body, fetched.content_type)
    chosen = select_entries(entries, keywords, last_polled_at=last_polled_at, now=now)
    queued = _queue(session, source.id, chosen)
    source.last_polled_at = now
    source.last_error = None
    source.consecutive_failures = 0
    session.commit()
    return queued


def _record_failure(session: Session, source: Source, message: str, now: datetime) -> None:
    session.rollback()
    source.last_polled_at = now
    source.last_error = message[:MAX_ERROR]
    source.consecutive_failures += 1
    session.commit()


def poll_due_sources(session: Session, fetch: FeedFetch, now: datetime) -> PollReport:
    """Poll every enabled source whose interval has passed; queue its new entries."""
    report = PollReport()
    sources = list(session.scalars(select(Source).where(Source.enabled).order_by(Source.slug)))
    session.commit()
    for source in sources:
        if not _due(source, now):
            continue
        report.polled += 1
        try:
            report.queued += _poll_one(session, source, fetch, now)
        except (FetchError, FeedError) as exc:
            report.failed += 1
            log.warning("source %s: %s", source.slug, exc)
            _record_failure(session, source, str(exc), now)
        except Exception as exc:
            # One broken source must never stop the run; only the type is logged.
            report.failed += 1
            log.error("source %s: unexpected %s", source.slug, type(exc).__name__)
            _record_failure(session, source, f"internal error: {type(exc).__name__}", now)
    return report
