"""FR-03 / FR-04: the migrated schema holds what later changes need and guards its ranges."""

import uuid
from datetime import UTC, datetime, timedelta

import pytest
from alembic.autogenerate import compare_metadata
from alembic.migration import MigrationContext
from sqlalchemy import Connection, select, text
from sqlalchemy.exc import DBAPIError, IntegrityError
from sqlalchemy.orm import Session

from learn_backend.models import (
    Base,
    Card,
    CardState,
    CardType,
    Lesson,
    LessonStatus,
    LessonType,
    Review,
    Topic,
    TopicKind,
)


@pytest.fixture
def lesson(db_session: Session) -> Lesson:
    topic = Topic(slug="phase-1", name="Phase 1", kind=TopicKind.phase)
    db_session.add(topic)
    db_session.flush()
    lesson = Lesson(topic_id=topic.id, type=LessonType.text, title="Tokens", body_md="# Tokens")
    db_session.add(lesson)
    db_session.commit()
    return lesson


@pytest.fixture
def card(db_session: Session, lesson: Lesson) -> Card:
    card = Card(lesson_id=lesson.id, type=CardType.recall, prompt="Q?", answer="A")
    db_session.add(card)
    db_session.commit()
    db_session.refresh(card)
    return card


def test_fr04_migration_matches_models(connection: Connection) -> None:
    context = MigrationContext.configure(connection)

    assert compare_metadata(context, Base.metadata) == []


@pytest.mark.parametrize(
    "card_type", [CardType.explain_back, CardType.code, CardType.image_occlusion]
)
def test_fr04_schema_holds_the_later_card_types(
    db_session: Session, lesson: Lesson, card_type: CardType
) -> None:
    card = Card(lesson_id=lesson.id, type=card_type, prompt="Explain it back")
    db_session.add(card)
    db_session.commit()
    db_session.expire_all()

    stored = db_session.scalar(select(Card).where(Card.id == card.id))
    assert stored is not None
    assert stored.type == card_type


def test_fr04_schema_rejects_unknown_card_type(db_session: Session, lesson: Lesson) -> None:
    with pytest.raises(DBAPIError):
        db_session.execute(
            text(
                "INSERT INTO cards (lesson_id, type, prompt) "
                "VALUES (:lesson_id, CAST(:type AS card_type), 'Q?')"
            ),
            {"lesson_id": lesson.id, "type": "podcast"},
        )
        db_session.commit()
    db_session.rollback()


def test_fr04_new_card_defaults(card: Card) -> None:
    assert card.state == CardState.new
    assert card.reps == 0
    assert card.lapses == 0
    assert card.stability is None
    assert card.difficulty is None
    assert card.last_review is None
    assert abs(card.due - datetime.now(UTC)) < timedelta(seconds=60)


def test_fr03_new_lesson_waits_in_the_inbox(db_session: Session, lesson: Lesson) -> None:
    db_session.refresh(lesson)

    assert lesson.status == LessonStatus.inbox


def _review(card: Card, rating: int, duration_ms: int) -> Review:
    return Review(
        card_id=card.id,
        rating=rating,
        reviewed_at=datetime.now(UTC),
        duration_ms=duration_ms,
    )


@pytest.mark.parametrize(("rating", "duration_ms"), [(0, 4200), (5, 4200), (3, -1)])
def test_fr04_review_rating_is_bounded(
    db_session: Session, card: Card, rating: int, duration_ms: int
) -> None:
    db_session.add(_review(card, rating, duration_ms))

    with pytest.raises(IntegrityError):
        db_session.commit()
    db_session.rollback()


def test_fr04_valid_review_commits(db_session: Session, card: Card) -> None:
    review = _review(card, 3, 4200)
    db_session.add(review)
    db_session.commit()
    db_session.expire_all()

    stored = db_session.get(Review, review.id)
    assert stored is not None
    assert (stored.rating, stored.duration_ms) == (3, 4200)
    assert isinstance(stored.id, uuid.UUID)


def test_fr04_card_with_reviews_cannot_be_deleted(db_session: Session, card: Card) -> None:
    db_session.add(_review(card, 3, 4200))
    db_session.commit()

    with pytest.raises(IntegrityError):
        db_session.execute(text("DELETE FROM cards WHERE id = :id"), {"id": card.id})
        db_session.commit()
    db_session.rollback()


def test_fr04_python_none_in_json_columns_is_sql_null(db_session: Session, card: Card) -> None:
    recall = Card(lesson_id=card.lesson_id, type=CardType.recall, prompt="Q", answer="A")
    recall.options = None
    review = _review(card, 3, 4200)
    review.llm_grade = None
    db_session.add_all([recall, review])
    db_session.commit()

    assert db_session.scalar(
        text("SELECT options IS NULL FROM cards WHERE id = :id"), {"id": recall.id}
    )
    assert db_session.scalar(
        text("SELECT llm_grade IS NULL FROM reviews WHERE id = :id"), {"id": review.id}
    )
