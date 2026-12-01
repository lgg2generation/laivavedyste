"""One grading step of the `grader` process (FR-24, SEC-01, NFR-01).

`grade_once` resets grades abandoned mid-call, claims the next pending grade (live
before late, then oldest), checks the daily grading budget, calls the model with
role `grade` and writes the result. Every database step ends in a commit, so no
transaction is open during the model call.

Log lines and `llm_calls` rows name the review id, outcome and tokens only: never
the answer text, the lesson or an exception's message (which could quote them).
Loaded only by the grader; the API never imports this module (NFR-01).
"""

import logging
import time
import uuid
from dataclasses import dataclass
from datetime import datetime, timedelta
from typing import TYPE_CHECKING, Literal

from sqlalchemy import func, select, update
from sqlalchemy.orm import Session

from learn_backend.grading import prompts
from learn_backend.llm import (
    InvalidOutput,
    LlmResult,
    Provider,
    ProviderError,
    ProviderFatal,
    Usage,
)
from learn_backend.llm.calls import estimate, record_call
from learn_backend.models import Card, Grade, Lesson, LlmCall

if TYPE_CHECKING:
    from learn_backend.worker.settings import GraderSettings

log = logging.getLogger("learn_backend.grading")

STALE_AFTER = timedelta(minutes=5)
MAX_ATTEMPTS = 3
BUDGET_WINDOW = timedelta(hours=24)

Outcome = Literal["graded", "idle"]


@dataclass(frozen=True)
class _Claimed:
    """What the model call needs, read while the grade was claimed (plain values)."""

    review_id: uuid.UUID
    attempts: int
    # The claim's time: a result is written only while the grade still holds this claim.
    claimed_at: datetime
    title: str
    body_md: str | None
    prompt: str
    answer: str | None
    explanation: str | None
    learner_answer: str


def _reset_stale(session: Session, now: datetime) -> None:
    """Grades left `grading` by a grader that died go back to `pending` (attempts + 1),
    or fail on their third attempt."""
    stale = (Grade.status == "grading") & (Grade.claimed_at < now - STALE_AFTER)
    session.execute(
        update(Grade)
        .where(stale, Grade.attempts + 1 >= MAX_ATTEMPTS)
        .values(
            status="failed",
            error="provider_error",
            attempts=Grade.attempts + 1,
            claimed_at=None,
        )
    )
    session.execute(
        update(Grade)
        .where(stale)
        .values(status="pending", attempts=Grade.attempts + 1, claimed_at=None)
    )
    session.commit()


def _claim(session: Session, now: datetime) -> _Claimed | None:
    grade = session.scalar(
        select(Grade)
        .where(Grade.status == "pending")
        .order_by(Grade.source == "late", Grade.created_at, Grade.review_id)
        .limit(1)
        .with_for_update(skip_locked=True)
    )
    if grade is None:
        session.commit()
        return None
    row = session.execute(
        select(Lesson.title, Lesson.body_md, Card.prompt, Card.answer, Card.explanation)
        .join(Lesson, Lesson.id == Card.lesson_id)
        .where(Card.id == grade.card_id)
    ).one()
    grade.status = "grading"
    grade.claimed_at = now
    claimed = _Claimed(
        review_id=grade.review_id,
        attempts=grade.attempts,
        claimed_at=now,
        title=row.title,
        body_md=row.body_md,
        prompt=row.prompt,
        answer=row.answer,
        explanation=row.explanation,
        learner_answer=grade.answer_text,
    )
    session.commit()
    return claimed


def _tokens_used(session: Session, now: datetime) -> int:
    used = session.scalar(
        select(func.coalesce(func.sum(LlmCall.input_tokens + LlmCall.output_tokens), 0)).where(
            LlmCall.purpose == "grade", LlmCall.created_at > now - BUDGET_WINDOW
        )
    )
    session.commit()
    return int(used or 0)


def _write(session: Session, claimed: _Claimed, **values: object) -> bool:
    """Write the grade only while it still holds this claim (`grading`, same claim time).
    A grade reset as stale (and maybe claimed again) meanwhile keeps its newer state;
    the lost write is dropped with a log line."""
    result = session.execute(
        update(Grade)
        .where(
            Grade.review_id == claimed.review_id,
            Grade.status == "grading",
            Grade.claimed_at == claimed.claimed_at,
        )
        .values(**values)
        .execution_options(synchronize_session=False)
    )
    session.commit()
    written = bool(getattr(result, "rowcount", 0))
    if not written:
        log.warning("grade %s: claim lost, result dropped", claimed.review_id)
    return written


def _retry_or_fail(session: Session, claimed: _Claimed) -> None:
    """A retryable failure: back to `pending` with attempts + 1, failed on the third."""
    attempts = claimed.attempts + 1
    if attempts >= MAX_ATTEMPTS:
        _write(
            session,
            claimed,
            status="failed",
            error="provider_error",
            attempts=attempts,
            claimed_at=None,
        )
    else:
        _write(session, claimed, status="pending", attempts=attempts, claimed_at=None)


def _call(session: Session, provider: Provider, claimed: _Claimed, now: datetime) -> LlmResult:
    """The model call, recorded in `llm_calls` whatever its outcome."""
    system = prompts.grade_system()
    blocks = prompts.grade_blocks(
        claimed.title,
        claimed.body_md,
        claimed.prompt,
        claimed.answer,
        claimed.explanation,
        claimed.learner_answer,
    )
    model = provider.model_for("grade")
    started = time.monotonic()

    def record(usage: Usage, outcome: str, error: str | None, unconfirmed: int = 0) -> None:
        if unconfirmed > 0:
            guess = estimate(system, blocks, prompts.GRADE_MAX_TOKENS)
            usage = Usage(
                usage.input_tokens + guess.input_tokens * unconfirmed,
                usage.output_tokens + guess.output_tokens * unconfirmed,
            )
        elapsed = time.monotonic() - started
        record_call(
            session,
            item_id=None,
            purpose="grade",
            provider=provider.name,
            model=model,
            usage=usage,
            outcome=outcome,
            duration_ms=int(elapsed * 1000),
            created_at=now + timedelta(seconds=elapsed),
            error=error,
        )

    try:
        result = provider.complete_json(
            system=system,
            data_blocks=blocks,
            schema=prompts.grade_schema(),
            model_role="grade",
            max_tokens=prompts.GRADE_MAX_TOKENS,
        )
    except InvalidOutput as exc:
        # The error count only: a schema error could name a field the model invented.
        record(
            exc.usage,
            "invalid_output",
            f"invalid output ({len(exc.errors)} errors)",
            exc.unconfirmed_attempts,
        )
        raise
    except ProviderFatal:
        record(Usage(0, 0), "error", "ProviderFatal")
        raise
    except ProviderError as exc:
        record(
            Usage(0, 0),
            "error",
            f"ProviderError {exc.status or 'network'}",
            exc.unconfirmed_attempts,
        )
        raise
    except Exception as exc:
        # Any other failure still gets its row (NFR-01): by type only, with an estimate,
        # since the request may have reached the model.
        record(Usage(0, 0), "error", type(exc).__name__, 1)
        raise
    if prompts.unsafe_reply_text(result.data):
        # Control or bidi characters in text the app shows: invalid, no retry (SEC-01).
        record(result.usage, "invalid_output", "invalid output (control characters)")
        raise InvalidOutput(["control characters"], result.usage)
    record(result.usage, "ok", None, result.unconfirmed_attempts)
    return result


def _grade(
    session: Session,
    provider: Provider,
    settings: "GraderSettings",
    claimed: _Claimed,
    now: datetime,
) -> None:
    started = time.monotonic()
    if _tokens_used(session, now) >= settings.max_tokens_per_day:
        _write(session, claimed, status="failed", error="budget", claimed_at=None)
        log.info("grade %s: failed budget", claimed.review_id)
        return
    try:
        result = _call(session, provider, claimed, now)
    except InvalidOutput:
        _write(session, claimed, status="failed", error="invalid_output", claimed_at=None)
        log.info("grade %s: failed invalid_output", claimed.review_id)
        return
    except ProviderError as exc:
        if exc.retryable:
            _retry_or_fail(session, claimed)
        else:
            _write(
                session,
                claimed,
                status="failed",
                error="provider_error",
                attempts=claimed.attempts + 1,
                claimed_at=None,
            )
        log.info("grade %s: provider error %s", claimed.review_id, exc.status or "network")
        return
    written = _write(
        session,
        claimed,
        status="done",
        score=result.data["score"],
        missing_points=list(result.data["missing_points"]),
        feedback=result.data["feedback"],
        claimed_at=None,
        graded_at=now + timedelta(seconds=time.monotonic() - started),
    )
    if not written:
        return
    log.info(
        "grade %s: done score=%d tokens=%d",
        claimed.review_id,
        result.data["score"],
        result.usage.total,
    )


def grade_once(
    session: Session, provider: Provider, settings: "GraderSettings", now: datetime
) -> Outcome:
    """Grade the next pending grade. `idle` when none was pending, else `graded` (the
    turn was used, whatever the grade's outcome). ProviderFatal (a bad key) returns the
    grade to `pending` without counting an attempt and is raised."""
    _reset_stale(session, now)
    claimed = _claim(session, now)
    if claimed is None:
        return "idle"
    try:
        _grade(session, provider, settings, claimed, now)
    except ProviderFatal:
        session.rollback()
        _write(session, claimed, status="pending", claimed_at=None)
        raise
    except Exception as exc:
        # Only the type: the message could quote the answer or the lesson.
        session.rollback()
        log.error("grade %s: unexpected %s", claimed.review_id, type(exc).__name__)
        _retry_or_fail(session, claimed)
    return "graded"
