"""FR-21: the first run of an ISO week writes last week's digest of skipped items."""

from datetime import UTC, datetime

from sqlalchemy import select
from sqlalchemy.orm import Session

from learn_backend.models import Card, IngestOrigin, IngestStatus, Lesson, LessonStatus, Topic
from learn_backend.pipeline.digest import maybe_write_digest
from pipelinehelpers import FakeFetch, add_item, provider, run

MONDAY = datetime(2026, 12, 7, 6, 0, tzinfo=UTC)  # 08:00 in Vilnius, 2026-W50


def _skipped(
    session: Session, n: int, relevance: int | None, reason: str, processed_at: datetime
) -> None:
    add_item(
        session,
        f"https://example.com/{n}",
        origin=IngestOrigin.source,
        title=f"Post {n}",
        status=IngestStatus.skipped,
        relevance=relevance,
        reason=reason,
        processed_at=processed_at,
    )


def _digests(session: Session) -> list[Lesson]:
    return list(session.scalars(select(Lesson).where(Lesson.title.startswith("Skipped in "))))


def test_fr21_mondays_run_writes_last_weeks_digest(db_session: Session) -> None:
    in_w49 = datetime(2026, 12, 2, 10, 0, tzinfo=UTC)
    _skipped(db_session, 1, 5, "marketing post", in_w49)
    _skipped(db_session, 2, 2, "off-topic", in_w49)
    _skipped(db_session, 3, 4, "minor release", in_w49)
    _skipped(db_session, 4, None, "duplicate of 00000000-0000-0000-0000-000000000001", in_w49)
    _skipped(
        db_session, 5, 3, "already a lesson elsewhere", datetime(2026, 11, 29, 21, 0, tzinfo=UTC)
    )
    _skipped(db_session, 6, 3, "this week", datetime(2026, 12, 7, 5, 0, tzinfo=UTC))
    fake = provider()

    run(db_session, fake, FakeFetch(), now=MONDAY)
    run(db_session, fake, FakeFetch(), now=MONDAY.replace(hour=12))

    [digest] = _digests(db_session)
    assert digest.title == "Skipped in 2026-W49"
    assert digest.digest_week == "2026-W49"
    assert digest.status == LessonStatus.inbox
    assert digest.type.value == "text"
    assert digest.source_url is None
    assert digest.seed_key is None
    topic = db_session.get(Topic, digest.topic_id)
    assert topic is not None and topic.slug == "news"
    assert db_session.scalars(select(Card).where(Card.lesson_id == digest.id)).first() is None
    entries = [line for line in (digest.body_md or "").splitlines() if line.startswith("- ")]
    assert entries == [
        "- [Post 1](https://example.com/1) — 5/10: marketing post",
        "- [Post 3](https://example.com/3) — 4/10: minor release",
        "- [Post 2](https://example.com/2) — 2/10: off-topic",
    ]
    assert fake.calls == []


def test_fr21_no_skipped_items_no_digest(db_session: Session) -> None:
    _skipped(db_session, 1, 3, "this week", datetime(2026, 12, 7, 5, 0, tzinfo=UTC))
    _skipped(db_session, 2, None, "duplicate of x", datetime(2026, 12, 2, 10, 0, tzinfo=UTC))

    run(db_session, provider(), FakeFetch(), now=MONDAY)

    assert _digests(db_session) == []
    assert maybe_write_digest(db_session, MONDAY) is None
