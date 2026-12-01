"""FR-13 / NFR-01: repair, budgets and errors in a pipeline run."""

from datetime import UTC, datetime, timedelta

import pytest
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from learn_backend.llm import ProviderError, ProviderFatal
from learn_backend.models import Card, IngestItem, IngestOrigin, IngestStatus, Lesson, LlmCall
from learn_backend.pipeline.fetch import FetchError
from pipelinehelpers import (
    NOW,
    FakeFetch,
    add_item,
    add_topic,
    provider,
    reply,
    run,
    score,
    valid_draft,
)


def _count(session: Session, model: type) -> int:
    return session.scalar(select(func.count()).select_from(model)) or 0


def _at(hour: int) -> datetime:
    return datetime(2026, 12, 1, hour, tzinfo=UTC)


def test_fr13_an_invalid_draft_is_repaired_once(db_session: Session) -> None:
    item = add_item(db_session)
    fake = provider(score(), valid_draft(cards=2), valid_draft(cards=3))

    run(db_session, fake)

    db_session.refresh(item)
    assert item.status == IngestStatus.drafted
    cards = db_session.scalars(select(Card).where(Card.lesson_id == item.lesson_id))
    assert len(list(cards)) == 3
    assert fake.roles == ["score", "draft", "draft"]
    blocks = {block.name: block.text for block in fake.calls[2].data_blocks}
    assert "cards" in blocks["validation_errors"]
    assert "3" in blocks["validation_errors"]


def test_fr13_the_repair_call_sees_the_previous_draft(db_session: Session) -> None:
    item = add_item(db_session)
    long_answer = valid_draft()
    long_answer["cards"][0]["answer"] = "a" * 61
    fake = provider(score(), long_answer, valid_draft())

    run(db_session, fake)

    db_session.refresh(item)
    assert item.status == IngestStatus.drafted
    blocks = {block.name: block.text for block in fake.calls[2].data_blocks}
    assert "a" * 61 in blocks["previous_draft"]
    assert "61 characters" in blocks["validation_errors"]


def test_fr13_a_draft_that_stays_invalid_writes_nothing(db_session: Session) -> None:
    item = add_item(db_session)
    draft = valid_draft()
    draft["cards"][0]["answer"] = "a" * 61
    fake = provider(score(), draft, draft)

    run(db_session, fake)

    db_session.refresh(item)
    assert item.status == IngestStatus.failed
    assert item.reason is not None
    assert item.reason.startswith("draft invalid:")
    assert "answer" in item.reason
    assert "61" in item.reason
    assert item.lesson_id is None
    assert _count(db_session, Lesson) == 0
    assert _count(db_session, Card) == 0


def test_fr13_item_cap_per_run(db_session: Session) -> None:
    items = [
        add_item(db_session, f"https://example.com/{h}", created_at=_at(h)) for h in (10, 11, 12)
    ]
    fake = provider(score(), valid_draft(), score(), valid_draft())

    report = run(db_session, fake, max_items_per_run=2)

    statuses = []
    for item in items:
        db_session.refresh(item)
        statuses.append((item.status, item.attempts))
    assert statuses == [
        (IngestStatus.drafted, 0),
        (IngestStatus.drafted, 0),
        (IngestStatus.new, 0),
    ]
    assert report.items == 2


def test_fr13_token_cap_per_run(db_session: Session) -> None:
    first = add_item(db_session, "https://example.com/1", origin=IngestOrigin.source)
    second = add_item(db_session, "https://example.com/2", origin=IngestOrigin.source)
    fake = provider(reply(score(3, "meh"), usage=(600, 500)), score())

    report = run(db_session, fake, max_tokens_per_run=1000)

    db_session.refresh(first)
    db_session.refresh(second)
    assert first.status == IngestStatus.skipped
    assert second.status == IngestStatus.new
    assert second.attempts == 0
    assert len(fake.calls) == 1
    assert report.status == "budget"


def _log_tokens(session: Session, total: int, age: timedelta) -> None:
    session.add(
        LlmCall(
            purpose="score",
            provider="fake",
            model="m",
            input_tokens=total - total // 2,
            output_tokens=total // 2,
            outcome="ok",
            duration_ms=1,
            created_at=NOW - age,
        )
    )
    session.commit()


@pytest.mark.parametrize(("recent", "calls"), [(5200, 0), (4000, 1)])
def test_fr13_rolling_daily_token_cap(db_session: Session, recent: int, calls: int) -> None:
    _log_tokens(db_session, recent, timedelta(hours=2))
    _log_tokens(db_session, 9000, timedelta(hours=25))
    item = add_item(db_session, origin=IngestOrigin.source)
    fake = provider(score(1, "low"))

    run(db_session, fake, max_tokens_per_day=5000)

    db_session.refresh(item)
    assert len(fake.calls) == calls
    if calls == 0:
        assert (item.status, item.attempts) == (IngestStatus.new, 0)
    else:
        assert fake.roles == ["score"]


def test_fr13_transient_fetch_errors_retry_then_fail(db_session: Session) -> None:
    item = add_item(db_session)
    fetch = FakeFetch(default=FetchError("timeout", transient=True))

    seen = []
    for _ in range(3):
        run(db_session, provider(), fetch)
        db_session.refresh(item)
        seen.append((item.status, item.attempts, item.last_error))

    assert seen[0] == (IngestStatus.new, 1, "timeout")
    assert seen[1] == (IngestStatus.new, 2, "timeout")
    assert seen[2][:2] == (IngestStatus.failed, 3)
    assert item.reason == "timeout"


def test_fr13_permanent_fetch_errors_fail_at_once(db_session: Session) -> None:
    item = add_item(db_session)
    fake = provider()

    run(db_session, fake, FakeFetch(default=FetchError("blocked address")))

    db_session.refresh(item)
    assert item.status == IngestStatus.failed
    assert item.reason == "blocked address"
    assert fake.calls == []


def test_fr13_non_retryable_provider_error_fails_the_item(db_session: Session) -> None:
    first = add_item(db_session, "https://example.com/1", created_at=_at(10))
    second = add_item(db_session, "https://example.com/2", created_at=_at(11))
    fake = provider(
        ProviderError("bad request", retryable=False, status=400), score(8), valid_draft()
    )

    run(db_session, fake)

    db_session.refresh(first)
    db_session.refresh(second)
    assert first.status == IngestStatus.failed
    assert first.reason == "provider error 400"
    assert second.status == IngestStatus.drafted


def test_fr13_retryable_provider_error_counts_an_attempt(db_session: Session) -> None:
    item = add_item(db_session)
    fake = provider(ProviderError("overloaded", retryable=True, status=529))

    run(db_session, fake)

    db_session.refresh(item)
    assert (item.status, item.attempts, item.last_error) == (
        IngestStatus.new,
        1,
        "provider error 529",
    )


def test_fr13_bad_provider_key_stops_the_run(db_session: Session) -> None:
    items = [add_item(db_session, f"https://example.com/{h}", created_at=_at(h)) for h in (10, 11)]
    fake = provider(ProviderFatal("provider rejected the API key (http 401)"))

    with pytest.raises(ProviderFatal):
        run(db_session, fake)

    for item in items:
        db_session.refresh(item)
        assert (item.status, item.attempts) == (IngestStatus.new, 0)
    assert _count(db_session, Lesson) == 0
    assert len(fake.calls) == 1


def test_fr13_a_scored_item_is_drafted_without_re_scoring(db_session: Session) -> None:
    add_topic(db_session, "phase-1")
    item = add_item(
        db_session, status=IngestStatus.scored, relevance=7, reason="r", topic_slug="phase-1"
    )
    fake = provider(valid_draft())

    run(db_session, fake)

    db_session.refresh(item)
    assert item.status == IngestStatus.drafted
    assert item.relevance == 7
    assert fake.roles == ["draft"]


def test_fr13_scored_items_go_before_new_ones(db_session: Session) -> None:
    new = add_item(db_session, "https://example.com/new", created_at=_at(1))
    scored = add_item(
        db_session,
        "https://example.com/scored",
        created_at=_at(5),
        status=IngestStatus.scored,
        relevance=7,
        reason="r",
        topic_slug="news",
    )
    fetch = FakeFetch()

    run(db_session, provider(valid_draft()), fetch, max_items_per_run=1)

    assert fetch.calls == [scored.url]
    db_session.refresh(new)
    assert new.status == IngestStatus.new


def test_fr13_a_draft_stopped_by_the_budget_stays_scored(db_session: Session) -> None:
    item = add_item(db_session)
    fake = provider(reply(score(), usage=(900, 200)))

    run(db_session, fake, max_tokens_per_run=1000)

    db_session.refresh(item)
    assert (item.status, item.relevance, item.attempts) == (IngestStatus.scored, 8, 0)
    assert _count(db_session, IngestItem) == 1
