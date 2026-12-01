"""FR-04: `cards.step` is set exactly when the card is learning or relearning."""

import pytest
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from learn_backend.models import Card, CardState, CardType, Lesson, LessonType, Topic, TopicKind


@pytest.fixture
def lesson(db_session: Session) -> Lesson:
    topic = Topic(slug="phase-1", name="Phase 1", kind=TopicKind.phase)
    db_session.add(topic)
    db_session.flush()
    lesson = Lesson(topic_id=topic.id, type=LessonType.text, title="Tokens")
    db_session.add(lesson)
    db_session.commit()
    return lesson


def _card(lesson: Lesson, state: CardState, step: int | None) -> Card:
    return Card(lesson_id=lesson.id, type=CardType.recall, prompt="Q?", state=state, step=step)


@pytest.mark.parametrize(
    ("state", "step"),
    [(CardState.learning, None), (CardState.review, 0), (CardState.learning, -1)],
)
def test_fr04_step_mismatch_is_rejected(
    db_session: Session, lesson: Lesson, state: CardState, step: int | None
) -> None:
    db_session.add(_card(lesson, state, step))

    with pytest.raises(IntegrityError):
        db_session.commit()
    db_session.rollback()


@pytest.mark.parametrize(
    ("state", "step"),
    [
        (CardState.learning, 1),
        (CardState.relearning, 0),
        (CardState.review, None),
        (CardState.new, None),
    ],
)
def test_fr04_step_matches_the_state(
    db_session: Session, lesson: Lesson, state: CardState, step: int | None
) -> None:
    card = _card(lesson, state, step)
    db_session.add(card)
    db_session.commit()
    db_session.expire_all()

    stored = db_session.get(Card, card.id)
    assert stored is not None
    assert (stored.state, stored.step) == (state, step)
