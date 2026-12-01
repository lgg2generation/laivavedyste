"""The inbox: lessons waiting for approval, approve and archive in one request (FR-11)."""

import uuid
from typing import Annotated

from fastapi import Depends
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from learn_backend.api.deps import protected_router
from learn_backend.api.errors import conflict, not_found
from learn_backend.db import get_session
from learn_backend.models import Card, IngestItem, Lesson, LessonStatus
from learn_backend.schemas import CardOut, InboxEntryOut, InboxIngestOut, LessonOut

router = protected_router("/inbox", "inbox")
SessionDep = Annotated[Session, Depends(get_session)]
NOT_IN_INBOX = "lesson is not in the inbox"


@router.get("")
def list_inbox(session: SessionDep) -> list[InboxEntryOut]:
    lessons = list(
        session.scalars(
            select(Lesson)
            .where(Lesson.status == LessonStatus.inbox)
            .order_by(Lesson.created_at.desc(), Lesson.id.desc())
        )
    )
    ids = [lesson.id for lesson in lessons]
    cards: dict[uuid.UUID, list[CardOut]] = {lesson_id: [] for lesson_id in ids}
    items: dict[uuid.UUID, InboxIngestOut] = {}
    if ids:
        for card in session.scalars(
            select(Card).where(Card.lesson_id.in_(ids)).order_by(Card.created_at, Card.id)
        ):
            cards[card.lesson_id].append(CardOut.model_validate(card))
        for item in session.scalars(select(IngestItem).where(IngestItem.lesson_id.in_(ids))):
            if item.lesson_id is not None:
                items[item.lesson_id] = InboxIngestOut(
                    item_id=item.id, url=item.url, relevance=item.relevance, reason=item.reason
                )
    return [
        InboxEntryOut(
            lesson=LessonOut.model_validate(lesson),
            cards=cards[lesson.id],
            ingest=items.get(lesson.id),
        )
        for lesson in lessons
    ]


def _inbox_lesson(session: Session, lesson_id: uuid.UUID) -> Lesson:
    lesson = session.get(Lesson, lesson_id, with_for_update=True)
    if lesson is None:
        raise not_found("lesson")
    if lesson.status != LessonStatus.inbox:
        raise conflict(NOT_IN_INBOX)
    return lesson


def _saved(session: Session, lesson: Lesson) -> LessonOut:
    session.commit()
    session.refresh(lesson)
    return LessonOut.model_validate(lesson)


@router.post("/{lesson_id}/approve")
def approve(lesson_id: uuid.UUID, session: SessionDep) -> LessonOut:
    """Into the deck, after every other lesson of its topic."""
    lesson = _inbox_lesson(session, lesson_id)
    highest = session.scalar(
        select(func.coalesce(func.max(Lesson.position), -1)).where(
            Lesson.topic_id == lesson.topic_id, Lesson.id != lesson.id
        )
    )
    lesson.status = LessonStatus.active
    lesson.position = int(highest) + 1
    return _saved(session, lesson)


@router.post("/{lesson_id}/archive")
def archive(lesson_id: uuid.UUID, session: SessionDep) -> LessonOut:
    lesson = _inbox_lesson(session, lesson_id)
    lesson.status = LessonStatus.archived
    return _saved(session, lesson)
