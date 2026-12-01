"""Shared error responses for the content routers."""

import uuid
from collections.abc import Iterable
from typing import Literal

from fastapi import HTTPException, status
from psycopg import errors as pg_errors
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session


def not_found(what: str) -> HTTPException:
    return HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=f"{what} not found")


def conflict(detail: str) -> HTTPException:
    return HTTPException(status_code=status.HTTP_409_CONFLICT, detail=detail)


def field_errors(
    errors: Iterable[tuple[str, str]], location: Literal["body", "query"] = "body"
) -> HTTPException:
    """422 in FastAPI's validation shape, so clients parse one format."""
    return HTTPException(
        status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
        detail=[
            {"type": "value_error", "loc": [location, field], "msg": message}
            for field, message in errors
        ],
    )


def is_unique_violation(exc: IntegrityError) -> bool:
    return isinstance(exc.orig, pg_errors.UniqueViolation)


def is_foreign_key_violation(exc: IntegrityError) -> bool:
    return isinstance(exc.orig, pg_errors.ForeignKeyViolation)


def delete_or_conflict(session: Session, row: object, what: str) -> None:
    """Delete a row; 409 when other rows still reference it (FKs are ON DELETE RESTRICT)."""
    session.delete(row)
    try:
        session.commit()
    except IntegrityError as exc:
        session.rollback()
        if is_foreign_key_violation(exc):
            raise conflict(f"{what} is still referenced") from None
        raise


def get_or_404[Row](session: Session, model: type[Row], row_id: uuid.UUID, what: str) -> Row:
    row = session.get(model, row_id)
    if row is None:
        raise not_found(what)
    return row


def commit_or_422(session: Session, reference_field: str) -> None:
    """Commit; a foreign-key violation (the referenced row vanished meanwhile) is a 422
    on `reference_field`, like the up-front existence check."""
    try:
        session.commit()
    except IntegrityError as exc:
        session.rollback()
        if is_foreign_key_violation(exc):
            raise field_errors([(reference_field, "unknown reference")]) from None
        raise
