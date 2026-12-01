"""GET /session/today?tz=<IANA>: the device's local day's session (FR-01)."""

from datetime import datetime
from typing import Annotated

from fastapi import Depends, Query, Request
from sqlalchemy.orm import Session

from learn_backend.api.deps import protected_router
from learn_backend.api.errors import field_errors
from learn_backend.clock import get_now
from learn_backend.days import MAX_TZ_NAME_LENGTH, day_window
from learn_backend.db import get_session
from learn_backend.schemas import CardOut, LessonOut, NewLessonOut, SessionOut
from learn_backend.sessions import build_session

router = protected_router("/session", "session")
SessionDep = Annotated[Session, Depends(get_session)]
NowDep = Annotated[datetime, Depends(get_now)]
TzQuery = Annotated[str, Query(max_length=MAX_TZ_NAME_LENGTH)]


@router.get("/today")
def get_today(tz: TzQuery, session: SessionDep, now: NowDep, request: Request) -> SessionOut:
    try:
        window = day_window(now, tz)
    except ValueError:
        raise field_errors([("tz", "unknown time zone")], location="query") from None
    max_reviews = request.app.state.settings.session_max_reviews
    today = build_session(session, window, max_reviews)
    new_lesson = None
    if today.new_lesson is not None:
        new_lesson = NewLessonOut(
            lesson=LessonOut.model_validate(today.new_lesson),
            cards=[CardOut.model_validate(card) for card in today.new_lesson_cards],
        )
    return SessionOut(
        date=window.date,
        tz=tz,
        day_start=window.start,
        day_end=window.end,
        reviews_due_total=today.reviews_due_total,
        reviews_done_today=today.reviews_done_today,
        max_reviews=max_reviews,
        reviews=[CardOut.model_validate(card) for card in today.reviews],
        new_lesson=new_lesson,
    )
