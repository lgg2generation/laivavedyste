"""FR-13 / FR-14 / NFR-01: the ingest queue and call log guard their ranges."""

from typing import Any

import pytest
from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from learn_backend.models import (
    IngestItem,
    IngestOrigin,
    IngestStatus,
    Lesson,
    LessonType,
    LlmCall,
    Topic,
    TopicKind,
)


def item(n: int = 1, **fields: Any) -> IngestItem:
    url = f"https://example.com/{n}"
    return IngestItem(origin=IngestOrigin.webhook, url=url, canonical_url=url, **fields)


def test_fr13_new_item_defaults(db_session: Session) -> None:
    row = item()
    db_session.add(row)
    db_session.commit()
    db_session.refresh(row)

    assert row.status == IngestStatus.new
    assert row.attempts == 0
    assert row.lesson_id is None


@pytest.mark.parametrize(
    "fields",
    [
        {"relevance": 11},
        {"relevance": -1},
        {"attempts": -1},
        {"status": IngestStatus.drafted},
        {"note": "n" * 501},
    ],
)
def test_fr13_item_ranges_are_enforced(db_session: Session, fields: dict[str, Any]) -> None:
    db_session.add(item(**fields))

    with pytest.raises(IntegrityError):
        db_session.commit()
    db_session.rollback()


def test_fr14_canonical_url_is_unique(db_session: Session) -> None:
    db_session.add(item(1))
    db_session.commit()
    duplicate = item(1)
    duplicate.url = "https://example.com/1?utm_source=x"
    db_session.add(duplicate)

    with pytest.raises(IntegrityError):
        db_session.commit()
    db_session.rollback()


def test_fr13_a_drafted_item_points_at_its_lesson(db_session: Session) -> None:
    topic = Topic(slug="news", name="News", kind=TopicKind.tag)
    db_session.add(topic)
    db_session.flush()
    lesson = Lesson(topic_id=topic.id, type=LessonType.text, title="T", body_md="B")
    db_session.add(lesson)
    db_session.flush()
    db_session.add(item(status=IngestStatus.drafted, lesson_id=lesson.id, relevance=10))
    db_session.commit()

    stored = db_session.scalar(select(IngestItem).where(IngestItem.lesson_id == lesson.id))
    assert stored is not None
    assert stored.status == IngestStatus.drafted


def call(**fields: Any) -> LlmCall:
    values: dict[str, Any] = {
        "purpose": "score",
        "provider": "fake",
        "model": "m",
        "outcome": "ok",
        "duration_ms": 5,
    }
    values.update(fields)
    return LlmCall(**values)


@pytest.mark.parametrize(
    "fields",
    [
        {"purpose": "grade-later"},
        {"outcome": "maybe"},
        {"input_tokens": -1},
        {"output_tokens": -1},
        {"duration_ms": -1},
    ],
)
def test_nfr01_call_log_ranges_are_enforced(db_session: Session, fields: dict[str, Any]) -> None:
    db_session.add(call(**fields))

    with pytest.raises(IntegrityError):
        db_session.commit()
    db_session.rollback()


def test_nfr01_call_log_keeps_tokens_per_item(db_session: Session) -> None:
    row = item()
    db_session.add(row)
    db_session.flush()
    db_session.add(call(item_id=row.id, input_tokens=600, output_tokens=40))
    db_session.commit()

    stored = db_session.scalar(select(LlmCall).where(LlmCall.item_id == row.id))
    assert stored is not None
    assert (stored.input_tokens, stored.output_tokens) == (600, 40)
