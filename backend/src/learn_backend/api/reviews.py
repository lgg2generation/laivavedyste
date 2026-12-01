"""POST /reviews: store one answer and apply FSRS to its card (FR-02).
GET /reviews?since=&limit=: review rows for the app's sync (FR-19).

Flow (design.md §4 of change add-fsrs-scheduling), in one transaction:
1. a stored review with the same id is a replay (200) or an `id_conflict` (409);
2. the card is locked `FOR UPDATE`, so two reviews of one card are serialised;
3. a review older than the card's last review is stored as history (`applied`
   false) and leaves the card alone;
4. otherwise the card is rescheduled from the client's `reviewed_at`;
5. an explain answer recorded offline (no grade with the review's id yet) queues
   a late grade in the same commit (FR-24); a grade never changes the schedule.
A primary-key clash at commit (the same id sent twice at once) rolls back and
retries once from step 1, where it becomes a replay.
"""

import uuid
from datetime import datetime, timedelta
from typing import Annotated

from fastapi import Depends, HTTPException, Query, Response, status
from pydantic import AwareDatetime
from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from learn_backend.api.deps import protected_router
from learn_backend.api.errors import field_errors, is_unique_violation
from learn_backend.clock import get_now
from learn_backend.db import get_session
from learn_backend.grading.queue import add_late_grade
from learn_backend.models import Card, CardState, Review
from learn_backend.scheduler import MIN_COUNTED_DURATION_MS, FsrsCard, review_card
from learn_backend.schemas import CardOut, ReviewCreate, ReviewOut, ReviewResult

router = protected_router("/reviews", "reviews")
SessionDep = Annotated[Session, Depends(get_session)]
NowDep = Annotated[datetime, Depends(get_now)]

MAX_CLOCK_SKEW = timedelta(minutes=5)
MAX_LIST_LIMIT = 1000
SinceQuery = Annotated[AwareDatetime | None, Query()]
LimitQuery = Annotated[int, Query(ge=1, le=MAX_LIST_LIMIT)]


def _id_conflict() -> HTTPException:
    return HTTPException(status_code=status.HTTP_409_CONFLICT, detail={"code": "id_conflict"})


def _find_review(session: Session, review_id: uuid.UUID) -> Review | None:
    return session.get(Review, review_id, populate_existing=True)


def _same_content(review: Review, body: ReviewCreate) -> bool:
    return (
        review.card_id == body.card_id
        and review.rating == body.rating
        and review.reviewed_at == body.reviewed_at
        and review.duration_ms == body.duration_ms
        and review.answer_mode == body.answer_mode
        and review.answer_text == body.answer_text
    )


def _result(session: Session, review: Review, card: Card) -> ReviewResult:
    session.refresh(review)
    session.refresh(card)
    return ReviewResult(review=ReviewOut.model_validate(review), card=CardOut.model_validate(card))


def _replay(session: Session, body: ReviewCreate) -> ReviewResult | None:
    existing = _find_review(session, body.id)
    if existing is None:
        return None
    if not _same_content(existing, body):
        raise _id_conflict()
    card = session.get(Card, existing.card_id)
    if card is None:  # cards with reviews cannot be deleted (FK RESTRICT)
        raise RuntimeError("review without a card")
    return _result(session, existing, card)


def _fsrs(card: Card) -> FsrsCard:
    return FsrsCard(
        state=card.state.value,
        step=card.step,
        stability=card.stability,
        difficulty=card.difficulty,
        due=card.due,
        last_review=card.last_review,
        reps=card.reps,
        lapses=card.lapses,
    )


def _apply(card: Card, scheduled: FsrsCard) -> None:
    card.state = CardState(scheduled.state)
    card.step = scheduled.step
    card.stability = scheduled.stability
    card.difficulty = scheduled.difficulty
    card.due = scheduled.due
    card.last_review = scheduled.last_review
    card.reps = scheduled.reps
    card.lapses = scheduled.lapses


def _store(session: Session, body: ReviewCreate, now: datetime) -> tuple[Review, Card]:
    card = session.scalar(select(Card).where(Card.id == body.card_id).with_for_update())
    if card is None:
        raise field_errors([("card_id", "unknown card")])
    applied = card.last_review is None or body.reviewed_at >= card.last_review
    if applied:
        _apply(card, review_card(_fsrs(card), body.rating, body.reviewed_at))
    review = Review(
        id=body.id,
        card_id=body.card_id,
        rating=body.rating,
        reviewed_at=body.reviewed_at,
        duration_ms=body.duration_ms,
        answer_mode=body.answer_mode,
        answer_text=body.answer_text,
        too_fast=body.duration_ms < MIN_COUNTED_DURATION_MS,
        applied=applied,
    )
    session.add(review)
    add_late_grade(session, card, review, now)
    session.commit()
    return review, card


@router.post("", status_code=status.HTTP_201_CREATED)
def create_review(
    body: ReviewCreate, session: SessionDep, now: NowDep, response: Response
) -> ReviewResult:
    if body.reviewed_at > now + MAX_CLOCK_SKEW:
        raise field_errors([("reviewed_at", "more than 5 minutes in the future")])
    for attempt in range(2):
        replayed = _replay(session, body)
        if replayed is not None:
            response.status_code = status.HTTP_200_OK
            return replayed
        try:
            review, card = _store(session, body, now)
        except IntegrityError as exc:
            # No foreign-key case: the card row is locked FOR UPDATE until the commit, and
            # cards with reviews cannot be deleted, so card_id cannot vanish meanwhile.
            session.rollback()
            if is_unique_violation(exc) and attempt == 0:
                continue  # the same id was stored meanwhile: step 1 makes it a replay
            raise
        return _result(session, review, card)
    raise RuntimeError("unreachable")  # pragma: no cover


@router.get("")
def list_reviews(
    session: SessionDep, since: SinceQuery = None, limit: LimitQuery = MAX_LIST_LIMIT
) -> list[ReviewOut]:
    """Rows created at or after `since` (inclusive, so the app's cursor may overlap),
    ordered by `created_at` then `id`, at most `limit`."""
    query = select(Review).order_by(Review.created_at, Review.id).limit(limit)
    if since is not None:
        query = query.where(Review.created_at >= since)
    return [ReviewOut.model_validate(review) for review in session.scalars(query)]
