"""FR-02: review rows carry `too_fast` (default false) and `applied` (default true)."""

from datetime import UTC, datetime

from sqlalchemy import text
from sqlalchemy.orm import Session

from learn_backend.models import Card, CardType, Lesson, LessonType, Review, Topic, TopicKind


def test_fr02_review_flags_default(db_session: Session) -> None:
    topic = Topic(slug="phase-1", name="Phase 1", kind=TopicKind.phase)
    db_session.add(topic)
    db_session.flush()
    lesson = Lesson(topic_id=topic.id, type=LessonType.text, title="Tokens")
    db_session.add(lesson)
    db_session.flush()
    card = Card(lesson_id=lesson.id, type=CardType.recall, prompt="Q?", answer="A")
    db_session.add(card)
    db_session.flush()

    review_id = db_session.scalar(
        text(
            "INSERT INTO reviews (card_id, rating, reviewed_at, duration_ms) "
            "VALUES (:card_id, 3, :at, 4200) RETURNING id"
        ),
        {"card_id": card.id, "at": datetime.now(UTC)},
    )
    db_session.commit()

    stored = db_session.get(Review, review_id)
    assert stored is not None
    assert (stored.too_fast, stored.applied) == (False, True)
