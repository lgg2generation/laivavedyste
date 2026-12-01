"""Today's session: due reviews up to the day's limit, then one new lesson (FR-01).

Queries follow design.md §2-§3 of change add-daily-session. The session is a
function of the stored rows, the day window and the limit only, so the app can
compute the same thing offline.
"""

import uuid
from dataclasses import dataclass

from sqlalchemy import ColumnElement, Select, distinct, func, select
from sqlalchemy.orm import Session, aliased

from learn_backend.days import DayWindow
from learn_backend.models import Card, CardState, Lesson, LessonStatus, Review, Topic

# Guard only: `again` and today's lesson cards have no slot limit by design (design.md §3).
MAX_UNCAPPED_ROWS = 500


@dataclass(frozen=True)
class TodaySession:
    window: DayWindow
    reviews: list[Card]
    reviews_due_total: int
    reviews_done_today: int
    new_lesson: Lesson | None
    new_lesson_cards: list[Card]


def _learned(lesson_id: ColumnElement[uuid.UUID], window: DayWindow) -> ColumnElement[bool]:
    """True when a card of the lesson has a review before the day started (FR-01):
    the lesson is learned, its text is not shown again."""
    card = aliased(Card)
    review = aliased(Review)
    return (
        select(review.id)
        .join(card, card.id == review.card_id)
        .where(card.lesson_id == lesson_id, review.reviewed_at < window.start)
        .exists()
    )


def _new_lesson(session: Session, window: DayWindow) -> Lesson | None:
    """First active lesson with a card and no review of any of its cards before the day."""
    has_card = select(Card.id).where(Card.lesson_id == Lesson.id).exists()
    return session.scalar(
        select(Lesson)
        .join(Topic, Topic.id == Lesson.topic_id)
        .where(Lesson.status == LessonStatus.active, has_card, ~_learned(Lesson.id, window))
        .order_by(Topic.position, Lesson.position, Lesson.created_at, Lesson.id)
        .limit(1)
    )


def _new_lesson_cards(session: Session, lesson: Lesson, window: DayWindow) -> list[Card]:
    """The lesson's cards never reviewed, plus those due before the day ends."""
    ever_reviewed = select(Review.id).where(Review.card_id == Card.id).exists()
    return list(
        session.scalars(
            select(Card)
            .where(Card.lesson_id == lesson.id, (~ever_reviewed) | (Card.due < window.end))
            .order_by(Card.created_at, Card.id)
            .limit(MAX_UNCAPPED_ROWS)
        )
    )


def _not_in_lesson(
    lesson_column: ColumnElement[uuid.UUID], lesson_id: uuid.UUID | None
) -> list[ColumnElement[bool]]:
    return [] if lesson_id is None else [lesson_column != lesson_id]


def _due(window: DayWindow, excluded: uuid.UUID | None) -> Select[tuple[Card]]:
    return (
        select(Card)
        .join(Lesson, Lesson.id == Card.lesson_id)
        .where(
            Lesson.status == LessonStatus.active,
            # A new card of a learned lesson (say an explain card added by a seed
            # re-import) is introduced here, without showing the lesson again.
            (Card.state != CardState.new) | _learned(Card.lesson_id, window),
            Card.due < window.end,
            *_not_in_lesson(Card.lesson_id, excluded),
        )
    )


def build_session(session: Session, window: DayWindow, max_reviews: int) -> TodaySession:
    lesson = _new_lesson(session, window)
    excluded = None if lesson is None else lesson.id

    # Every review row in the window counts, applied or history-only. The card is
    # aliased so this subquery never correlates with the outer query's cards.
    reviewed_card = aliased(Card)
    reviewed_today = (
        select(distinct(Review.card_id))
        .join(reviewed_card, reviewed_card.id == Review.card_id)
        .where(
            Review.reviewed_at >= window.start,
            Review.reviewed_at < window.end,
            *_not_in_lesson(reviewed_card.lesson_id, excluded),
        )
    )
    done_today = session.scalar(select(func.count()).select_from(reviewed_today.subquery())) or 0
    due = _due(window, excluded)
    due_total = session.scalar(select(func.count()).select_from(due.subquery())) or 0
    # Cards already reviewed today and due again take no slot (design.md §3).
    again = list(
        session.scalars(
            due.where(Card.id.in_(reviewed_today))
            .order_by(Card.due, Card.id)
            .limit(MAX_UNCAPPED_ROWS)
        )
    )
    fresh = list(
        session.scalars(
            due.where(Card.id.not_in(reviewed_today))
            .order_by(Card.due, Card.id)
            .limit(max(0, max_reviews - done_today))
        )
    )
    reviews = sorted(again + fresh, key=lambda card: (card.due, card.id))

    return TodaySession(
        window=window,
        reviews=reviews,
        reviews_due_total=due_total,
        reviews_done_today=done_today,
        new_lesson=lesson,
        new_lesson_cards=[] if lesson is None else _new_lesson_cards(session, lesson, window),
    )
