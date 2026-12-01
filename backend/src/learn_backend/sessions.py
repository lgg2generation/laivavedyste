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


def _new_lesson(session: Session, window: DayWindow) -> Lesson | None:
    """First active lesson with a card that had no review before the day started."""
    card = aliased(Card)
    review = aliased(Review)
    reviewed_before_today = (
        select(review.id)
        .where(review.card_id == card.id, review.reviewed_at < window.start)
        .exists()
    )
    has_unseen_card = (
        select(card.id).where(card.lesson_id == Lesson.id, ~reviewed_before_today).exists()
    )
    return session.scalar(
        select(Lesson)
        .join(Topic, Topic.id == Lesson.topic_id)
        .where(Lesson.status == LessonStatus.active, has_unseen_card)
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
            Card.state != CardState.new,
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
