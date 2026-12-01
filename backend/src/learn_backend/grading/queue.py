"""Queueing grades from the API (FR-24): the live-queue limit and late grading.

Loaded by the API process: it writes and counts `grades` rows only and never
imports `grading.run` or anything that calls a model (NFR-01).
"""

from datetime import datetime, timedelta

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from learn_backend.grading.prompts import MAX_ANSWER_TEXT
from learn_backend.models import AnswerMode, Card, CardType, Grade, Review

# Live grades pending or grading at once; late grades wait behind them uncapped.
MAX_LIVE_QUEUE = 20
# Answers recorded offline longer ago than this are not graded late.
LATE_GRADE_WINDOW = timedelta(days=7)
# pg_advisory_xact_lock key serialising the live-queue count and insert.
LIVE_QUEUE_LOCK = 0x6C757F24


def live_queue_full(session: Session) -> bool:
    """Take the queue lock (held until the transaction ends), then count the live
    grades still waiting, so two concurrent requests cannot both pass a full queue."""
    session.execute(select(func.pg_advisory_xact_lock(LIVE_QUEUE_LOCK)))
    live = session.scalar(
        select(func.count())
        .select_from(Grade)
        .where(Grade.status.in_(["pending", "grading"]), Grade.source == "live")
    )
    return (live or 0) >= MAX_LIVE_QUEUE


def add_late_grade(session: Session, card: Card, review: Review, now: datetime) -> None:
    """Queue a late grade for an explain answer recorded offline, in the review's
    transaction. Never changes the review or the card."""
    if review.answer_text is None:
        return
    # Python slices code points, so the cut never splits one.
    text = review.answer_text[:MAX_ANSWER_TEXT]
    if (
        card.type != CardType.explain_back
        or not text.strip()
        or review.reviewed_at < now - LATE_GRADE_WINDOW
        or session.get(Grade, review.id) is not None
    ):
        return
    spoken = review.answer_mode == AnswerMode.spoken
    session.add(
        Grade(
            review_id=review.id,
            card_id=card.id,
            answer_text=text,
            source="late",
            answer_mode=AnswerMode.spoken if spoken else AnswerMode.typed,
            status="pending",
        )
    )
