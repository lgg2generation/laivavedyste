"""Lessons CRUD with per-type rules (FR-03)."""

import uuid
from typing import Annotated, Any

from fastapi import Depends, Response, status
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from learn_backend.api.deps import protected_router
from learn_backend.api.errors import commit_or_422, delete_or_conflict, field_errors, get_or_404
from learn_backend.content_rules import lesson_errors
from learn_backend.db import get_session
from learn_backend.models import Lesson, LessonStatus, Topic
from learn_backend.schemas import LessonCreate, LessonOut, LessonUpdate

router = protected_router("/lessons", "lessons")
SessionDep = Annotated[Session, Depends(get_session)]

_RULE_FIELDS = ("type", "body_md", "media_url", "video_start_s", "video_end_s", "source_url")


def _get(session: Session, lesson_id: uuid.UUID) -> Lesson:
    return get_or_404(session, Lesson, lesson_id, "lesson")


def _check(session: Session, fields: dict[str, Any]) -> None:
    errors = lesson_errors(fields)
    if fields.get("topic_id") is not None and session.get(Topic, fields["topic_id"]) is None:
        errors.append(("topic_id", "unknown topic"))
    if errors:
        raise field_errors(errors)


def _next_position(session: Session, topic_id: uuid.UUID) -> int:
    """API-created lessons go after every lesson already in the topic (FR-03)."""
    highest = session.scalar(
        select(func.coalesce(func.max(Lesson.position), -1)).where(Lesson.topic_id == topic_id)
    )
    return int(highest if highest is not None else -1) + 1


def _saved(session: Session, lesson: Lesson) -> LessonOut:
    commit_or_422(session, "topic_id")
    session.refresh(lesson)
    return LessonOut.model_validate(lesson)


@router.post("", status_code=status.HTTP_201_CREATED)
def create_lesson(body: LessonCreate, session: SessionDep) -> LessonOut:
    fields = body.model_dump()
    _check(session, fields)
    fields["status"] = LessonStatus(fields["status"])
    fields["position"] = _next_position(session, fields["topic_id"])
    lesson = Lesson(**fields)
    session.add(lesson)
    return _saved(session, lesson)


@router.get("")
def list_lessons(
    session: SessionDep,
    status: LessonStatus | None = None,
    topic_id: uuid.UUID | None = None,
) -> list[LessonOut]:
    query = select(Lesson).order_by(Lesson.position, Lesson.created_at, Lesson.id)
    if status is not None:
        query = query.where(Lesson.status == status)
    if topic_id is not None:
        query = query.where(Lesson.topic_id == topic_id)
    return [LessonOut.model_validate(lesson) for lesson in session.scalars(query)]


@router.get("/{lesson_id}")
def get_lesson(lesson_id: uuid.UUID, session: SessionDep) -> LessonOut:
    return LessonOut.model_validate(_get(session, lesson_id))


@router.patch("/{lesson_id}")
def update_lesson(lesson_id: uuid.UUID, body: LessonUpdate, session: SessionDep) -> LessonOut:
    lesson = _get(session, lesson_id)
    changes = body.changes()
    merged = {name: getattr(lesson, name) for name in _RULE_FIELDS}
    merged.update(changes)
    _check(session, merged)
    for name, value in changes.items():
        setattr(lesson, name, value)
    return _saved(session, lesson)


@router.delete("/{lesson_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_lesson(lesson_id: uuid.UUID, session: SessionDep) -> Response:
    delete_or_conflict(session, _get(session, lesson_id), "lesson")
    return Response(status_code=status.HTTP_204_NO_CONTENT)
