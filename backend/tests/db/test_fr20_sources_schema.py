"""FR-20 / FR-21: sources, source items and digest lessons guard their rules in the schema."""

from typing import Any

import pytest
from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from learn_backend.models import (
    IngestItem,
    IngestOrigin,
    Lesson,
    LessonType,
    Source,
    SourceKind,
    Topic,
    TopicKind,
)
from pipelinehelpers import add_source


def _item(n: int, **fields: Any) -> IngestItem:
    url = f"https://example.com/{n}"
    return IngestItem(url=url, canonical_url=url, **fields)


def _commit_fails(session: Session) -> None:
    with pytest.raises(IntegrityError):
        session.commit()
    session.rollback()


def test_fr20_new_source_defaults(db_session: Session) -> None:
    source = Source(slug="blog", kind=SourceKind.feed, url="https://blog.example.com/feed")
    db_session.add(source)
    db_session.commit()
    db_session.refresh(source)

    assert source.enabled is True
    assert source.keywords == []
    assert source.poll_interval_hours == 6
    assert source.consecutive_failures == 0
    assert source.last_polled_at is None


def test_fr20_origin_source_without_source_id_raises(db_session: Session) -> None:
    db_session.add(_item(1, origin=IngestOrigin.source))

    _commit_fails(db_session)


def test_fr20_webhook_items_name_no_source(db_session: Session) -> None:
    source = add_source(db_session)
    db_session.add(_item(1, origin=IngestOrigin.webhook, source_id=source.id))

    _commit_fails(db_session)


def test_fr20_a_source_item_keeps_its_source(db_session: Session) -> None:
    source = add_source(db_session)
    db_session.add(_item(1, origin=IngestOrigin.source, source_id=source.id, feed_summary="S"))
    db_session.commit()

    stored = db_session.scalar(select(IngestItem).where(IngestItem.source_id == source.id))
    assert stored is not None
    assert stored.feed_summary == "S"


@pytest.mark.parametrize(
    "fields",
    [
        {"slug": "Not A Slug"},
        {"poll_interval_hours": 0},
        {"poll_interval_hours": 169},
        {"consecutive_failures": -1},
        {"last_error": "e" * 501},
    ],
)
def test_fr20_source_ranges_are_enforced(db_session: Session, fields: dict[str, Any]) -> None:
    values: dict[str, Any] = {"slug": "s", "kind": SourceKind.feed, "url": "https://x.example"}
    db_session.add(Source(**{**values, **fields}))

    _commit_fails(db_session)


def test_fr20_feed_summary_is_capped(db_session: Session) -> None:
    source = add_source(db_session)
    db_session.add(
        _item(1, origin=IngestOrigin.source, source_id=source.id, feed_summary="x" * 5001)
    )

    _commit_fails(db_session)


def _digest(topic: Topic, week: str) -> Lesson:
    return Lesson(
        topic_id=topic.id, type=LessonType.text, title=f"Skipped in {week}", digest_week=week
    )


def test_fr21_duplicate_digest_week_raises(db_session: Session) -> None:
    topic = Topic(slug="news", name="News", kind=TopicKind.tag)
    db_session.add(topic)
    db_session.flush()
    db_session.add(_digest(topic, "2026-W49"))
    db_session.commit()
    db_session.add(_digest(topic, "2026-W49"))

    _commit_fails(db_session)


def test_fr21_digest_week_has_the_iso_format(db_session: Session) -> None:
    topic = Topic(slug="news", name="News", kind=TopicKind.tag)
    db_session.add(topic)
    db_session.flush()
    db_session.add(_digest(topic, "week 49"))

    _commit_fails(db_session)
