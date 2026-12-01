"""One pipeline run: queued items → inbox lessons (FR-13, FR-20, NFR-01, SEC-01).

For each item, oldest first: skip it if its URL is already a lesson; fetch it
with the safe fetcher and extract its text; skip it if the same text was seen
under another URL; ask the model for a relevance score; keep it (score ≥ 6, or
any score for items sent by hand); ask for a draft and check it against the
quality rules; write the lesson and its cards in status `inbox`.

No transaction is held open across a network call: each item is claimed,
worked on, and written in separate transactions, and every model call's
`llm_calls` row is committed as soon as the call returns.
"""

import hashlib
import json
import logging
import time
import uuid
from collections.abc import Callable, Sequence
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any, Literal, NoReturn

from sqlalchemy import Connection, Select, case, func, select
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.orm import Session

from learn_backend.content_quality import draft_errors
from learn_backend.llm import (
    DataBlock,
    InvalidOutput,
    LlmResult,
    ModelRole,
    Provider,
    ProviderError,
    ProviderFatal,
    Usage,
)
from learn_backend.llm.calls import record_call
from learn_backend.models import (
    Card,
    CardType,
    IngestItem,
    IngestOrigin,
    IngestStatus,
    Lesson,
    LessonStatus,
    LessonType,
    LlmCall,
    Topic,
)
from learn_backend.pipeline import prompts
from learn_backend.pipeline.digest import maybe_write_digest
from learn_backend.pipeline.extract import MIN_TEXT_CHARS, html_to_text
from learn_backend.pipeline.fetch import Fetched, FetchError
from learn_backend.pipeline.lock import acquire_run_lock, release_run_lock
from learn_backend.pipeline.sources import FeedFetch, poll_due_sources, sync_sources
from learn_backend.pipeline.topics import news_topic

log = logging.getLogger("learn_backend.pipeline")

KEEP_THRESHOLD = 6
MAX_ATTEMPTS = 3
MAX_REASON = 500
Fetch = Callable[[str], Fetched]
Purpose = Literal["score", "draft", "repair"]


@dataclass(frozen=True)
class PipelineSettings:
    max_items_per_run: int = 20
    max_tokens_per_run: int = 300_000
    max_tokens_per_day: int = 1_000_000


@dataclass
class RunReport:
    status: Literal["finished", "locked", "budget"] = "finished"
    items: int = 0
    drafted: int = 0
    skipped: int = 0
    failed: int = 0
    retried: int = 0
    tokens: int = 0
    item_ids: list[uuid.UUID] = field(default_factory=list)


class _ItemDone(Exception):
    """The item reached a final state (or was left for later); move to the next one."""


class _BudgetExhausted(Exception):
    """A token budget is used up: stop calling the model, leave the item as it is."""


def _short(text: str) -> str:
    return text[:MAX_REASON]


def _estimate(system: str, blocks: Sequence[DataBlock], max_tokens: int) -> Usage:
    """Upper-bound guess for a call whose reply never arrived: ~3 characters per input
    token, and every output token it was allowed."""
    characters = len(system) + sum(len(block.text) + len(block.name) + 64 for block in blocks)
    return Usage(characters // 3, max_tokens)


def content_hash(text: str) -> str:
    """sha256 of the text lowercased with whitespace collapsed (design §5)."""
    normalised = " ".join(text.lower().split())
    return hashlib.sha256(normalised.encode("utf-8")).hexdigest()


@dataclass
class _Staged:
    """What a fetch learned about the item. Held in memory while the run talks to the
    network or the model, and written only together with the item's next state."""

    title: str | None
    text: str  # cut to what the model gets
    chars: int
    content_hash: str | None = None


class _Run:
    """One run. No transaction is open while it fetches or calls the model: every read
    ends with a commit, and item changes are made only right before their commit."""

    def __init__(
        self,
        session: Session,
        provider: Provider,
        fetch: Fetch,
        settings: PipelineSettings,
        now: datetime,
    ) -> None:
        self.session = session
        self.provider = provider
        self.fetch = fetch
        self.settings = settings
        self.now = now
        self.report = RunReport()
        self.staged: _Staged | None = None
        self._started = time.monotonic()

    def _clock(self) -> datetime:
        """The run's `now` plus the time the run has taken so far."""
        return self.now + timedelta(seconds=time.monotonic() - self._started)

    def _read[T](self, statement: Select[tuple[T]]) -> T | None:
        """One scalar read in its own short transaction."""
        value = self.session.scalar(statement)
        self.session.commit()
        return value

    # Claim

    def _next_item(self) -> IngestItem | None:
        query = (
            select(IngestItem)
            .where(IngestItem.status.in_([IngestStatus.scored, IngestStatus.new]))
            .order_by(
                case((IngestItem.status == IngestStatus.scored, 0), else_=1),
                IngestItem.created_at,
                IngestItem.id,
            )
            .limit(1)
        )
        if self.report.item_ids:
            query = query.where(IngestItem.id.not_in(self.report.item_ids))
        return self._read(query)

    def run(self) -> RunReport:
        while self.report.items < self.settings.max_items_per_run:
            item = self._next_item()
            if item is None:
                break
            self.report.items += 1
            self.report.item_ids.append(item.id)
            self.staged = None
            try:
                self._process(item)
            except _ItemDone:
                pass
            except _BudgetExhausted:
                # The item stays exactly as it was for the next run.
                self.session.rollback()
                self.report.status = "budget"
                log.info("token budget used up; run stops")
                break
            except ProviderFatal:
                self.session.rollback()
                raise
            except Exception as exc:
                # Backstop: an unexpected error on one item must not wedge the queue.
                # Only the type is logged: the message could hold fetched text.
                self.session.rollback()
                log.error("item %s: unexpected %s", item.id, type(exc).__name__)
                self.staged = None
                try:
                    self._transient(item, f"internal error: {type(exc).__name__}")
                except _ItemDone:
                    pass
        return self.report

    # Item states (each ends in a commit)

    def _apply_staged(self, item: IngestItem) -> None:
        if self.staged is not None:
            item.title = self.staged.title or item.title
            item.text_chars = self.staged.chars
            if self.staged.content_hash is not None:
                item.content_hash = self.staged.content_hash

    def _finish(self, item: IngestItem, status: IngestStatus, reason: str) -> NoReturn:
        self._apply_staged(item)
        item.status = status
        item.reason = _short(reason)
        item.processed_at = self._clock()
        self.session.commit()
        if status == IngestStatus.skipped:
            self.report.skipped += 1
        elif status == IngestStatus.failed:
            self.report.failed += 1
        log.info("item %s %s", item.id, status.value)
        raise _ItemDone

    def _transient(self, item: IngestItem, message: str) -> NoReturn:
        """Leave the status for the next run; the third attempt fails the item."""
        self.session.rollback()
        item.attempts += 1
        item.last_error = _short(message)
        if item.attempts >= MAX_ATTEMPTS:
            self._finish(item, IngestStatus.failed, message)
        self.session.commit()
        self.report.retried += 1
        raise _ItemDone

    # Work

    def _process(self, item: IngestItem) -> None:
        if self._read(select(Lesson.id).where(Lesson.source_url == item.canonical_url).limit(1)):
            self._finish(item, IngestStatus.skipped, "already a lesson")
        staged = self._fetch_text(item)
        if item.status == IngestStatus.new:
            self._score(item, staged)
        self._draft(item, staged)

    def _fetch_text(self, item: IngestItem) -> _Staged:
        try:
            # The canonical URL: IDNA host, no tracking parameters, no fragment.
            fetched = self.fetch(item.canonical_url)
        except FetchError as exc:
            if exc.transient:
                self._transient(item, str(exc))
            self._finish(item, IngestStatus.failed, str(exc))
        extracted = html_to_text(fetched.body, fetched.content_type)
        text, title = extracted.text, extracted.title
        if len(text) < MIN_TEXT_CHARS and len(item.feed_summary or "") >= MIN_TEXT_CHARS:
            # Short page (a video, a JS-only site): the entry's feed summary and title
            # stand in. Still untrusted text, still only in data blocks (SEC-01).
            text, title = item.feed_summary or "", title or item.title
        self.staged = staged = _Staged(
            title=title,
            text=text[: prompts.MAX_MODEL_TEXT],
            chars=len(text),
        )
        if len(text) < MIN_TEXT_CHARS:
            self._finish(item, IngestStatus.failed, "too little text")
        staged.content_hash = content_hash(text)
        duplicate = self._read(
            select(IngestItem.id)
            .where(
                IngestItem.content_hash == staged.content_hash,
                IngestItem.id != item.id,
                IngestItem.status != IngestStatus.failed,
            )
            .order_by(IngestItem.created_at, IngestItem.id)
            .limit(1)
        )
        if duplicate is not None:
            self._finish(item, IngestStatus.skipped, f"duplicate of {duplicate}")
        return staged

    # Model calls

    def _blocks(self, item: IngestItem, staged: _Staged) -> list[DataBlock]:
        blocks = []
        if staged.title:
            blocks.append(DataBlock("page_title", staged.title))
        if item.note:
            blocks.append(DataBlock("ingest_note", item.note))
        blocks.append(DataBlock("article_text", staged.text))
        return blocks

    def _call(
        self,
        item: IngestItem,
        purpose: Purpose,
        *,
        system: str,
        blocks: Sequence[DataBlock],
        schema: dict[str, Any],
        max_tokens: int,
    ) -> LlmResult:
        self._check_budget()
        role: ModelRole = "score" if purpose == "score" else "draft"
        model = self.provider.model_for(role)
        started = time.monotonic()

        def record(usage: Usage, outcome: str, error: str | None, unconfirmed: int = 0) -> None:
            # Attempts that ended in a transport error or timeout may have reached the
            # model: count a conservative estimate for each against both budgets.
            if unconfirmed > 0:
                guess = _estimate(system, blocks, max_tokens)
                usage = Usage(
                    usage.input_tokens + guess.input_tokens * unconfirmed,
                    usage.output_tokens + guess.output_tokens * unconfirmed,
                )
            self.report.tokens += usage.total
            record_call(
                self.session,
                item_id=item.id,
                purpose=purpose,
                provider=self.provider.name,
                model=model,
                usage=usage,
                outcome=outcome,
                duration_ms=int((time.monotonic() - started) * 1000),
                created_at=self._clock(),
                error=error,
            )

        try:
            result = self.provider.complete_json(
                system=system,
                data_blocks=blocks,
                schema=schema,
                model_role=role,
                max_tokens=max_tokens,
            )
        except InvalidOutput as exc:
            record(exc.usage, "invalid_output", "; ".join(exc.errors[:3]), exc.unconfirmed_attempts)
            raise
        except ProviderFatal:
            record(Usage(0, 0), "error", "ProviderFatal")
            raise
        except ProviderError as exc:
            record(
                Usage(0, 0),
                "error",
                f"ProviderError {exc.status or 'network'}",
                exc.unconfirmed_attempts,
            )
            message = f"provider error {exc.status or 'network'}"
            if exc.retryable:
                self._transient(item, message)
            self._finish(item, IngestStatus.failed, message)
        record(result.usage, "ok", None, result.unconfirmed_attempts)
        return result

    def _check_budget(self) -> None:
        if self.report.tokens >= self.settings.max_tokens_per_run:
            raise _BudgetExhausted
        since = self._clock() - timedelta(hours=24)
        used = self._read(
            select(func.coalesce(func.sum(LlmCall.input_tokens + LlmCall.output_tokens), 0)).where(
                LlmCall.created_at > since
            )
        )
        if int(used or 0) >= self.settings.max_tokens_per_day:
            raise _BudgetExhausted

    def _score(self, item: IngestItem, staged: _Staged) -> None:
        slugs = list(self.session.scalars(select(Topic.slug)))
        self.session.commit()
        try:
            result = self._call(
                item,
                "score",
                system=prompts.score_system(),
                blocks=self._blocks(item, staged),
                schema=prompts.score_schema(slugs),
                max_tokens=prompts.SCORE_MAX_TOKENS,
            )
        except InvalidOutput as exc:
            self._finish(item, IngestStatus.failed, "score invalid: " + "; ".join(exc.errors[:3]))
        item.relevance = int(result.data["relevance"])
        item.reason = _short(str(result.data["reason"]))
        item.topic_slug = str(result.data["topic"])
        if item.origin == IngestOrigin.source and item.relevance < KEEP_THRESHOLD:
            self._finish(item, IngestStatus.skipped, item.reason)
        # Hand-sent (webhook) items skip the threshold; their score is still recorded.
        self._apply_staged(item)
        item.status = IngestStatus.scored
        self.session.commit()

    def _draft(self, item: IngestItem, staged: _Staged) -> None:
        blocks = self._blocks(item, staged)
        draft, errors = self._draft_call(
            item,
            "draft",
            system=prompts.draft_system(self.now),
            blocks=blocks,
        )
        if errors:
            # One repair call: the same data plus our own error messages and, when it
            # could be read, the previous draft, all as data blocks (SEC-01).
            repair_blocks = [*blocks, DataBlock("validation_errors", "\n".join(errors))]
            if draft is not None:
                repair_blocks.append(DataBlock("previous_draft", previous_draft_text(draft)))
            draft, errors = self._draft_call(
                item, "repair", system=prompts.repair_system(self.now), blocks=repair_blocks
            )
        if errors or draft is None:
            self._finish(item, IngestStatus.failed, "draft invalid: " + "; ".join(errors[:3]))
        try:
            self._write(item, draft)
        except SQLAlchemyError as exc:
            log.warning("item %s: writing the lesson failed (%s)", item.id, type(exc).__name__)
            self._transient(item, f"write failed: {type(exc).__name__}")

    def _draft_call(
        self, item: IngestItem, purpose: Purpose, *, system: str, blocks: Sequence[DataBlock]
    ) -> tuple[dict[str, Any] | None, list[str]]:
        """(draft, errors): the draft is None when the reply failed its schema."""
        try:
            result = self._call(
                item,
                purpose,
                system=system,
                blocks=blocks,
                schema=prompts.DRAFT_SCHEMA,
                max_tokens=prompts.DRAFT_MAX_TOKENS,
            )
        except InvalidOutput as exc:
            return None, list(exc.errors) or ["reply did not match the draft schema"]
        return result.data, draft_errors(result.data)

    # Write

    def _topic(self, slug: str | None) -> Topic:
        topic = self.session.scalar(select(Topic).where(Topic.slug == (slug or "")))
        return topic if topic is not None else news_topic(self.session)

    def _write(self, item: IngestItem, draft: dict[str, Any]) -> None:
        topic = self._topic(item.topic_slug)
        highest = self.session.scalar(
            select(func.coalesce(func.max(Lesson.position), -1)).where(Lesson.topic_id == topic.id)
        )
        lesson = Lesson(
            topic_id=topic.id,
            type=LessonType.text,
            title=draft["title"].strip(),
            body_md=draft["body_md"],
            source_url=item.canonical_url,
            status=LessonStatus.inbox,
            position=int(highest) + 1,
        )
        self.session.add(lesson)
        self.session.flush()
        for card in draft["cards"]:
            card_type = CardType(card["type"])
            self.session.add(
                Card(
                    lesson_id=lesson.id,
                    type=card_type,
                    prompt=card["prompt"].strip(),
                    answer=card["answer"].strip(),
                    explanation=(card.get("explanation") or "").strip() or None,
                    options=(
                        [o.strip() for o in card["options"]]
                        if card_type == CardType.multiple_choice
                        else None
                    ),
                )
            )
        self._apply_staged(item)
        item.lesson_id = lesson.id
        item.topic_slug = topic.slug
        item.status = IngestStatus.drafted
        item.processed_at = self._clock()
        self.session.commit()
        self.report.drafted += 1
        log.info("item %s drafted", item.id)


def run_once(
    session: Session,
    *,
    provider: Provider,
    fetch: Fetch,
    settings: PipelineSettings,
    now: datetime,
    lock_connection: Connection | None = None,
    feed_fetch: FeedFetch | None = None,
    sources_path: Path | str | None = None,
) -> RunReport:
    """Process up to `settings.max_items_per_run` queued items. See the module docstring.

    With `lock_connection` (the worker always passes one), the run first takes the
    run lock on it and reports `locked` without touching any item if another
    connection holds it; the lock is released when the run ends, also when it raises.

    Before the item loop, under the lock: with `sources_path`, the sources file is
    synced into `sources`; with `feed_fetch`, every due source is polled and its new
    entries queued (FR-20); then last week's digest is written if due (FR-21). None
    of these steps can stop the run.

    Raises ProviderFatal (bad or missing key): the run stops and the item being
    processed is left as it was.
    """
    if lock_connection is not None and not acquire_run_lock(lock_connection):
        return RunReport(status="locked")
    try:
        _prepare(session, now, feed_fetch=feed_fetch, sources_path=sources_path)
        return _Run(session, provider, fetch, settings, now).run()
    finally:
        if lock_connection is not None:
            try:
                release_run_lock(lock_connection)
            except SQLAlchemyError as exc:
                # Never mask the run's own error; closing the connection frees the lock.
                log.warning("releasing the run lock failed (%s)", type(exc).__name__)


def _prepare(
    session: Session,
    now: datetime,
    *,
    feed_fetch: FeedFetch | None,
    sources_path: Path | str | None,
) -> None:
    """Sync and poll the news sources, write last week's digest of skipped items
    (FR-21); any failure is logged and the run goes on."""
    steps: list[tuple[str, Callable[[], object]]] = []
    if sources_path is not None:
        steps.append(("sync sources", lambda: sync_sources(session, sources_path)))
    if feed_fetch is not None:

        def poll() -> None:
            polled = poll_due_sources(session, feed_fetch, now)
            log.info(
                "sources: polled=%d failed=%d queued=%d",
                polled.polled,
                polled.failed,
                polled.queued,
            )

        steps.append(("poll sources", poll))
    steps.append(("weekly digest", lambda: maybe_write_digest(session, now)))
    for name, step in steps:
        try:
            step()
        except Exception as exc:
            session.rollback()
            log.error("%s failed (%s); the run goes on", name, type(exc).__name__)


def previous_draft_text(draft: dict[str, Any]) -> str:
    return json.dumps(draft, ensure_ascii=False, indent=1)
