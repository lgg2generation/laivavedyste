"""FR-13 / NFR-01: one bad item never wedges the queue, no transaction is held across
network or model calls, and every way a run can stop leaves items consistent."""

from datetime import UTC, datetime
from typing import Any

import pytest
from sqlalchemy import func, select
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.orm import Session

from drafthelpers import valid_draft, words
from learn_backend.llm import ProviderError, ProviderFatal
from learn_backend.llm.fake import FakeCall, FakeProvider
from learn_backend.models import IngestItem, IngestOrigin, IngestStatus, Lesson, LlmCall
from learn_backend.pipeline import process
from learn_backend.pipeline.fetch import Fetched
from learn_backend.pipeline.process import content_hash, run_once
from learn_backend.worker import EXIT_FATAL, EXIT_OK, SCHEMA_HEAD, Deps, main
from pipelinehelpers import (
    NOW,
    FakeFetch,
    add_item,
    article_html,
    page,
    provider,
    reply,
    run,
    score,
)


def _at(hour: int) -> datetime:
    return datetime(2026, 12, 1, hour, tzinfo=UTC)


def _count(session: Session, model: type) -> int:
    return session.scalar(select(func.count()).select_from(model)) or 0


def _state(session: Session, item: IngestItem) -> tuple[Any, ...]:
    session.refresh(item)
    return (
        item.status,
        item.attempts,
        item.last_error,
        item.title,
        item.text_chars,
        item.content_hash,
        item.relevance,
        item.processed_at,
    )


class BrokenFetch(FakeFetch):
    """Raises an unexpected error for one URL; serves every other URL normally."""

    def __init__(self, broken: str) -> None:
        super().__init__()
        self.broken = broken

    def __call__(self, url: str) -> Fetched:
        if url == self.broken:
            self.calls.append(url)
            raise RuntimeError("parser exploded on hostile page text")
        return super().__call__(url)


def test_fr13_an_unexpected_error_fails_the_item_after_3_runs(
    db_session: Session, caplog: pytest.LogCaptureFixture
) -> None:
    bad = add_item(db_session, "https://example.com/bad", created_at=_at(9))
    good = add_item(db_session, "https://example.com/good", created_at=_at(10))
    fetch = BrokenFetch("https://example.com/bad")

    run(db_session, provider(score(), valid_draft()), fetch)
    db_session.refresh(good)
    assert good.status == IngestStatus.drafted
    attempts = [_state(db_session, bad)[:3]]
    for _ in range(2):
        run(db_session, provider(), fetch)
        attempts.append(_state(db_session, bad)[:3])

    assert attempts == [
        (IngestStatus.new, 1, "internal error: RuntimeError"),
        (IngestStatus.new, 2, "internal error: RuntimeError"),
        (IngestStatus.failed, 3, "internal error: RuntimeError"),
    ]
    assert bad.reason == "internal error: RuntimeError"
    assert "parser exploded" not in caplog.text


def test_fr13_a_hostile_charset_does_not_wedge_the_queue(db_session: Session) -> None:
    item = add_item(db_session)
    body = f'<meta charset="idna"><article><p>{words(300)}</p></article>'.encode() + b"\xff"
    hostile = Fetched("https://example.com/mcp", 200, "text/html; charset=idna", body)
    fake = provider(score(), valid_draft())

    run(db_session, fake, FakeFetch(default=hostile))

    db_session.refresh(item)
    assert item.status == IngestStatus.drafted


class Guard:
    """Fails the test if the session holds a transaction during a network or model call."""

    def __init__(self, session: Session) -> None:
        self.session = session
        self.checks = 0

    def check(self) -> None:
        self.checks += 1
        assert not self.session.in_transaction(), "transaction open across a call"

    def fetch(self, inner: FakeFetch) -> Any:
        def guarded(url: str) -> Fetched:
            self.check()
            return inner(url)

        return guarded

    def reply(self, scripted: Any) -> Any:
        def guarded(call: FakeCall) -> Any:
            self.check()
            return scripted

        return guarded


def test_fr13_no_transaction_is_open_during_fetches_and_model_calls(db_session: Session) -> None:
    add_item(db_session, "https://example.com/1", created_at=_at(9))
    add_item(db_session, "https://example.com/2", created_at=_at(10), origin=IngestOrigin.source)
    guard = Guard(db_session)
    short = valid_draft(cards=2)
    fake = provider(
        guard.reply(score()),
        guard.reply(short),
        guard.reply(valid_draft()),
        guard.reply(score(1, "low")),
    )

    run(db_session, fake, guard.fetch(FakeFetch()))  # type: ignore[arg-type]

    assert fake.roles == ["score", "draft", "draft", "score"]
    assert guard.checks == 6


def test_fr13_a_budget_stop_leaves_the_item_unchanged(db_session: Session) -> None:
    add_item(db_session, "https://example.com/1", created_at=_at(9), origin=IngestOrigin.source)
    second = add_item(db_session, "https://example.com/2", created_at=_at(10))
    before = _state(db_session, second)
    fake = provider(reply(score(3, "meh"), usage=(600, 500)))

    report = run(db_session, fake, max_tokens_per_run=1000)

    assert report.status == "budget"
    assert _state(db_session, second) == before
    assert before[3:6] == (None, None, None)


def test_fr13_a_bad_key_leaves_the_item_unchanged(db_session: Session) -> None:
    item = add_item(db_session)
    before = _state(db_session, item)

    with pytest.raises(ProviderFatal):
        run(db_session, provider(ProviderFatal("401")))

    assert _state(db_session, item) == before


def test_fr13_a_failed_item_with_the_same_text_is_not_a_duplicate(db_session: Session) -> None:
    text = words(300)
    add_item(
        db_session,
        "https://example.com/old",
        created_at=_at(8),
        status=IngestStatus.failed,
        content_hash=content_hash(text),
        reason="draft invalid: x",
    )
    item = add_item(db_session, "https://example.com/new", created_at=_at(9))
    fetch = FakeFetch({"https://example.com/new": page(article_html(text))})

    run(db_session, provider(score(), valid_draft()), fetch)

    db_session.refresh(item)
    assert item.status == IngestStatus.drafted


def _network_error() -> ProviderError:
    return ProviderError("provider connection error (ReadTimeout)", retryable=True, status=None)


def test_nfr01_a_lost_reply_counts_an_estimate_against_both_caps(db_session: Session) -> None:
    first = add_item(db_session, "https://example.com/1", created_at=_at(9))
    second = add_item(db_session, "https://example.com/2", created_at=_at(10))

    report = run(db_session, provider(_network_error()), max_tokens_per_run=1000)

    [row] = db_session.scalars(select(LlmCall).where(LlmCall.item_id == first.id))
    assert (row.outcome, row.output_tokens) == ("error", 300)
    assert row.input_tokens > 1000  # 600 words of article plus the system prompt
    assert report.tokens == row.input_tokens + row.output_tokens
    assert report.status == "budget"
    db_session.refresh(second)
    assert (second.status, second.attempts) == (IngestStatus.new, 0)

    later = provider(score(), valid_draft())
    run(db_session, later, max_tokens_per_day=row.input_tokens + row.output_tokens)
    assert later.calls == []


def test_nfr01_an_http_error_counts_no_tokens(db_session: Session) -> None:
    item = add_item(db_session)

    run(db_session, provider(ProviderError("busy", retryable=True, status=503)))

    [row] = db_session.scalars(select(LlmCall).where(LlmCall.item_id == item.id))
    assert (row.input_tokens, row.output_tokens) == (0, 0)


def test_fr13_retryable_provider_errors_fail_the_item_on_the_third_attempt(
    db_session: Session,
) -> None:
    item = add_item(db_session)

    for _ in range(3):
        run(db_session, provider(ProviderError("overloaded", retryable=True, status=529)))

    db_session.refresh(item)
    assert (item.status, item.attempts, item.reason) == (
        IngestStatus.failed,
        3,
        "provider error 529",
    )


def test_fr13_a_failed_lesson_write_is_retried(
    db_session: Session, monkeypatch: pytest.MonkeyPatch
) -> None:
    item = add_item(db_session)

    def broken(self: object, slug: str | None) -> None:
        raise SQLAlchemyError("disk full")

    monkeypatch.setattr(process._Run, "_topic", broken)

    run(db_session, provider(score(), valid_draft()))

    db_session.refresh(item)
    assert (item.status, item.attempts, item.last_error) == (
        IngestStatus.scored,
        1,
        "write failed: SQLAlchemyError",
    )
    assert _count(db_session, Lesson) == 0


ENV = {
    "DATABASE_URL": "postgresql+psycopg://learn:pw@db:5432/learn",
    "ANTHROPIC_API_KEY": "-".join(["fake", "key"]),
    "LLM_MODEL_SCORE": "score-model",
    "LLM_MODEL_DRAFT": "draft-model",
}


def _cli(session: Session, fake: FakeProvider) -> int:
    def make_runner(settings: Any) -> Any:
        return lambda: run_once(
            session, provider=fake, fetch=FakeFetch(), settings=settings.pipeline, now=NOW
        )

    return main(
        ["run-once"],
        ENV,
        Deps(make_runner=make_runner, schema_revision=lambda settings: SCHEMA_HEAD),
    )


def test_fr13_worker_run_once_drafts_through_the_pipeline(db_session: Session) -> None:
    item = add_item(db_session)

    assert _cli(db_session, provider(score(), valid_draft())) == EXIT_OK

    db_session.refresh(item)
    assert item.status == IngestStatus.drafted


def test_fr13_worker_run_once_exits_1_on_a_bad_key(db_session: Session) -> None:
    items = [add_item(db_session, f"https://example.com/{h}", created_at=_at(h)) for h in (9, 10)]

    assert _cli(db_session, provider(ProviderFatal("401"))) == EXIT_FATAL

    for item in items:
        db_session.refresh(item)
        assert (item.status, item.attempts) == (IngestStatus.new, 0)
    assert _count(db_session, Lesson) == 0
    assert _count(db_session, IngestItem) == 2


def test_nfr01_each_timed_out_attempt_counts_an_estimate(db_session: Session) -> None:
    """Two timeouts, then a final 529: twice the estimate, against both caps."""
    item = add_item(db_session, "https://example.com/1", created_at=_at(9))
    run(db_session, provider(_network_error()))  # one unconfirmed attempt: the baseline
    [one] = db_session.scalars(select(LlmCall).where(LlmCall.item_id == item.id))
    single = one.input_tokens + one.output_tokens
    later = add_item(db_session, "https://example.com/2", created_at=_at(10))
    twice = ProviderError("overloaded", retryable=True, status=529, unconfirmed_attempts=2)

    report = run(db_session, provider(twice), max_tokens_per_run=2 * single)

    rows = list(db_session.scalars(select(LlmCall).where(LlmCall.item_id == item.id)))
    assert len(rows) == 2
    [second] = [row for row in rows if row.id != one.id]
    assert (second.input_tokens, second.output_tokens) == (
        2 * one.input_tokens,
        2 * one.output_tokens,
    )
    assert report.tokens == 2 * single
    assert report.status == "budget"
    db_session.refresh(later)
    assert (later.status, later.attempts) == (IngestStatus.new, 0)

    blocked = provider(score(), valid_draft())
    run(db_session, blocked, max_tokens_per_day=3 * single)
    assert blocked.calls == []


def test_nfr01_an_unexpected_provider_failure_is_still_logged(db_session: Session) -> None:
    item = add_item(db_session)

    def boom(call: FakeCall) -> Any:
        raise RuntimeError("boom")

    run(db_session, provider(boom))

    [row] = db_session.scalars(select(LlmCall).where(LlmCall.item_id == item.id))
    assert (row.purpose, row.outcome, row.error) == ("score", "error", "RuntimeError")
    assert row.output_tokens > 0  # an estimate: the request may have reached the model
    db_session.refresh(item)
    assert (item.status, item.attempts) == (IngestStatus.new, 1)
