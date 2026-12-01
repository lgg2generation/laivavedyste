"""`POST /grades` queues a live grade; `GET /grades/{review_id}` reads it (FR-24).

The API only writes and reads `grades` rows: it never calls a model and holds no
provider key. The `grader` process does the grading (NFR-01). It may import
`grading.prompts` (stdlib), never `grading.run` (`scripts/check_llm_boundary.py`).

`POST /grades` order (design.md §4): replay by `review_id` (200 same content, 409
`id_conflict` otherwise), card check (422 `card_id`), the live queue limit (429,
counted under a transaction-scoped advisory lock), insert and commit (202). A
primary-key race at commit retries once as a replay.
"""

import uuid
from typing import Annotated

from fastapi import Depends, HTTPException, Response, status
from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from learn_backend.api.deps import protected_router
from learn_backend.api.errors import field_errors, is_unique_violation, not_found
from learn_backend.db import get_session
from learn_backend.grading.queue import live_queue_full
from learn_backend.models import AnswerMode, Card, CardType, Grade
from learn_backend.schemas import GradeCreate, GradeOut

router = protected_router("/grades", "grades")
SessionDep = Annotated[Session, Depends(get_session)]


def _same_content(grade: Grade, body: GradeCreate) -> bool:
    return (
        grade.card_id == body.card_id
        and grade.answer_text == body.answer_text
        and grade.answer_mode.value == body.answer_mode
    )


def _replay(session: Session, body: GradeCreate) -> GradeOut | None:
    existing = session.get(Grade, body.review_id, populate_existing=True)
    if existing is None:
        return None
    if not _same_content(existing, body):
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail={"code": "id_conflict"})
    return GradeOut.of(existing)


def _store(session: Session, body: GradeCreate) -> Grade:
    card_type = session.scalar(select(Card.type).where(Card.id == body.card_id))
    if card_type != CardType.explain_back:
        raise field_errors([("card_id", "must be an existing explain_back card")])
    if live_queue_full(session):
        raise HTTPException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS, detail={"code": "grade_queue_full"}
        )
    grade = Grade(
        review_id=body.review_id,
        card_id=body.card_id,
        answer_text=body.answer_text,
        source="live",
        answer_mode=AnswerMode(body.answer_mode),
        status="pending",
    )
    session.add(grade)
    session.commit()
    return grade


@router.post("", status_code=status.HTTP_202_ACCEPTED)
def request_grade(body: GradeCreate, session: SessionDep, response: Response) -> GradeOut:
    for attempt in range(2):
        replayed = _replay(session, body)
        if replayed is not None:
            response.status_code = status.HTTP_200_OK
            return replayed
        try:
            grade = _store(session, body)
        except IntegrityError as exc:
            session.rollback()
            if is_unique_violation(exc) and attempt == 0:
                continue  # stored meanwhile under the same id: a replay now
            raise
        session.refresh(grade)
        return GradeOut.of(grade)
    raise RuntimeError("unreachable")  # pragma: no cover


@router.get("/{review_id}")
def get_grade(review_id: uuid.UUID, session: SessionDep) -> GradeOut:
    grade = session.get(Grade, review_id)
    if grade is None:
        raise not_found("grade")
    return GradeOut.of(grade)
