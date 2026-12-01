"""One pipeline run: queued items → inbox lessons (FR-13, NFR-01, SEC-01, design §2-§7).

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
from typing import Any, Literal, NoReturn

from sqlalchemy import Connection, case, func, select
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
    TopicKind,
)
from learn_backend.pipeline import prompts
from learn_backend.pipeline.extract import MIN_TEXT_CHARS, html_to_text
from learn_backend.pipeline.fetch import Fetched, FetchError
from learn_backend.pipeline.lock import acquire_run_lock, release_run_lock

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


def content_hash(text: str) -> str:
    """sha256 of the text lowercased with whitespace collapsed (design §5)."""
    normalised = " ".join(text.lower().split())
    return hashlib.sha256(normalised.encode("utf-8")).hexdigest()


class _Run:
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
        item = self.session.scalar(query)
        self.session.commit()
        return item

    def run(self) -> RunReport:
        while self.report.items < self.settings.max_items_per_run:
            item = self._next_item()
            if item is None:
                break
            self.report.items += 1
            self.report.item_ids.append(item.id)
            try:
                self._process(item)
            except _ItemDone:
                pass
            except _BudgetExhausted:
                # Drop any pending change to the item: it stays as it was for the next run.
                self.session.rollback()
                self.report.status = "budget"
                log.info("token budget used up; run stops")
                break
        return self.report

    # Final states

    def _finish(self, item: IngestItem, status: IngestStatus, reason: str) -> NoReturn:
        item.status = status
        item.reason = _short(reason)
        item.processed_at = self.now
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
        if self._already_a_lesson(item):
            self._finish(item, IngestStatus.skipped, "already a lesson")

        title, text = self._fetch_text(item)

        if item.status == IngestStatus.new:
            self._score(item, title, text)
        self._draft(item, title, text)

    def _already_a_lesson(self, item: IngestItem) -> bool:
        found = self.session.scalar(
            select(Lesson.id).where(Lesson.source_url == item.canonical_url).limit(1)
        )
        self.session.commit()
        return found is not None

    def _fetch_text(self, item: IngestItem) -> tuple[str | None, str]:
        try:
            fetched = self.fetch(item.url)
        except FetchError as exc:
            self._fetch_failed(item, exc)
        extracted = html_to_text(fetched.body, fetched.content_type)
        item.title = extracted.title
        item.text_chars = extracted.chars
        if extracted.chars < MIN_TEXT_CHARS:
            self._finish(item, IngestStatus.failed, "too little text")
        item.content_hash = content_hash(extracted.text)
        duplicate = self.session.scalar(
            select(IngestItem.id)
            .where(
                IngestItem.content_hash == item.content_hash,
                IngestItem.id != item.id,
                IngestItem.status != IngestStatus.failed,
            )
            .order_by(IngestItem.created_at, IngestItem.id)
            .limit(1)
        )
        if duplicate is not None:
            self._finish(item, IngestStatus.skipped, f"duplicate of {duplicate}")
        return extracted.title, extracted.text[: prompts.MAX_MODEL_TEXT]

    def _fetch_failed(self, item: IngestItem, exc: FetchError) -> NoReturn:
        if exc.transient:
            self._transient(item, str(exc))
        self._finish(item, IngestStatus.failed, str(exc))

    # Model calls

    def _blocks(self, item: IngestItem, title: str | None, text: str) -> list[DataBlock]:
        blocks = []
        if title:
            blocks.append(DataBlock("page_title", title))
        if item.note:
            blocks.append(DataBlock("ingest_note", item.note))
        blocks.append(DataBlock("article_text", text))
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

        def record(usage: Usage, outcome: str, error: str | None) -> None:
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
                created_at=self.now,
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
            record(exc.usage, "invalid_output", "; ".join(exc.errors[:3]))
            raise
        except ProviderFatal:
            record(Usage(0, 0), "error", "ProviderFatal")
            raise
        except ProviderError as exc:
            record(Usage(0, 0), "error", f"ProviderError {exc.status or 'network'}")
            message = f"provider error {exc.status or 'network'}"
            if exc.retryable:
                self._transient(item, message)
            self._finish(item, IngestStatus.failed, message)
        record(result.usage, "ok", None)
        return result

    def _check_budget(self) -> None:
        if self.report.tokens >= self.settings.max_tokens_per_run:
            raise _BudgetExhausted
        since = self.now - timedelta(hours=24)
        used = self.session.scalar(
            select(func.coalesce(func.sum(LlmCall.input_tokens + LlmCall.output_tokens), 0)).where(
                LlmCall.created_at > since
            )
        )
        if int(used or 0) >= self.settings.max_tokens_per_day:
            raise _BudgetExhausted

    def _score(self, item: IngestItem, title: str | None, text: str) -> None:
        slugs = list(self.session.scalars(select(Topic.slug)))
        self.session.commit()
        try:
            result = self._call(
                item,
                "score",
                system=prompts.score_system(),
                blocks=self._blocks(item, title, text),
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
        item.status = IngestStatus.scored
        self.session.commit()

    def _draft(self, item: IngestItem, title: str | None, text: str) -> None:
        blocks = self._blocks(item, title, text)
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
        if topic is None:
            topic = self.session.scalar(select(Topic).where(Topic.slug == prompts.NEWS_TOPIC))
        if topic is None:
            highest = self.session.scalar(select(func.coalesce(func.max(Topic.position), -1)))
            topic = Topic(
                slug=prompts.NEWS_TOPIC,
                name="News",
                kind=TopicKind.tag,
                position=int(highest) + 1,
            )
            self.session.add(topic)
            self.session.flush()
        return topic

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
        item.lesson_id = lesson.id
        item.topic_slug = topic.slug
        item.status = IngestStatus.drafted
        item.processed_at = self.now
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
) -> RunReport:
    """Process up to `settings.max_items_per_run` queued items. See the module docstring.

    With `lock_connection` (the worker always passes one), the run first takes the
    run lock on it and reports `locked` without touching any item if another
    connection holds it; the lock is released when the run ends, also when it raises.

    Raises ProviderFatal (bad or missing key): the run stops and the item being
    processed is left as it was.
    """
    if lock_connection is not None and not acquire_run_lock(lock_connection):
        return RunReport(status="locked")
    try:
        return _Run(session, provider, fetch, settings, now).run()
    finally:
        if lock_connection is not None:
            release_run_lock(lock_connection)


def previous_draft_text(draft: dict[str, Any]) -> str:
    return json.dumps(draft, ensure_ascii=False, indent=1)
