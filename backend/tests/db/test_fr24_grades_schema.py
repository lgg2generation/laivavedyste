"""FR-24: the grades table guards its states, and llm_calls accepts purpose `grade`."""

import uuid
from typing import Any

import pytest
from sqlalchemy import Connection, inspect
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from learn_backend.models import (
    AnswerMode,
    Card,
    CardType,
    Grade,
    Lesson,
    LessonType,
    LlmCall,
    Topic,
    TopicKind,
)


@pytest.fixture
def card(db_session: Session) -> Card:
    topic = Topic(slug="phase-1", name="Phase 1", kind=TopicKind.phase)
    db_session.add(topic)
    db_session.flush()
    lesson = Lesson(topic_id=topic.id, type=LessonType.text, title="Tokens", body_md="B")
    db_session.add(lesson)
    db_session.flush()
    card = Card(lesson_id=lesson.id, type=CardType.explain_back, prompt="Explain.", answer="A")
    db_session.add(card)
    db_session.commit()
    return card


def _grade(card: Card, **fields: Any) -> Grade:
    values: dict[str, Any] = {
        "review_id": uuid.uuid4(),
        "card_id": card.id,
        "answer_text": "Lithuanian splits into more tokens.",
        "source": "live",
        "answer_mode": AnswerMode.spoken,
    }
    values.update(fields)
    return Grade(**values)


def test_fr24_the_grades_schema(connection: Connection) -> None:
    inspector = inspect(connection)

    assert "grades" in inspector.get_table_names()
    assert "llm_grade" not in {c["name"] for c in inspector.get_columns("reviews")}


@pytest.mark.parametrize(
    "fields",
    [
        {"status": "done", "score": 4, "missing_points": [], "feedback": "ok"},
        {"status": "done", "missing_points": [], "feedback": "ok"},
        {"status": "failed"},
        {"status": "pending", "score": 2},
        {"source": "other"},
    ],
)
def test_fr24_grade_rows_are_checked(
    db_session: Session, card: Card, fields: dict[str, Any]
) -> None:
    db_session.add(_grade(card, **fields))

    with pytest.raises(IntegrityError):
        db_session.commit()
    db_session.rollback()


def test_fr24_a_done_grade_commits(db_session: Session, card: Card) -> None:
    grade = _grade(card, status="done", score=2, missing_points=["x"], feedback="ok")
    db_session.add(grade)
    db_session.commit()
    db_session.refresh(grade)

    assert (grade.status, grade.score, grade.attempts) == ("done", 2, 0)


def _call(purpose: str) -> LlmCall:
    return LlmCall(
        purpose=purpose,
        provider="fake",
        model="m",
        input_tokens=1,
        output_tokens=1,
        outcome="ok",
        duration_ms=0,
    )


def test_fr24_llm_calls_accept_purpose_grade(db_session: Session) -> None:
    db_session.add(_call("grade"))
    db_session.commit()

    db_session.add(_call("other"))
    with pytest.raises(IntegrityError):
        db_session.commit()
    db_session.rollback()
