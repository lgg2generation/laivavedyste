"""Cards CRUD with per-type rules and read-only FSRS state (FR-04)."""

import uuid
from typing import Annotated, Any

from fastapi import Depends, Response, status
from sqlalchemy import select
from sqlalchemy.orm import Session

from learn_backend.api.deps import protected_router
from learn_backend.api.errors import delete_or_conflict, field_errors, not_found
from learn_backend.content_rules import card_errors
from learn_backend.db import get_session
from learn_backend.models import Card, Lesson
from learn_backend.schemas import CardCreate, CardOut, CardUpdate

router = protected_router("/cards", "cards")
SessionDep = Annotated[Session, Depends(get_session)]

_RULE_FIELDS = ("type", "prompt", "answer", "explanation", "options")


def _get(session: Session, card_id: uuid.UUID) -> Card:
    card = session.get(Card, card_id)
    if card is None:
        raise not_found("card")
    return card


def _check(fields: dict[str, Any]) -> None:
    errors = card_errors(fields)
    if errors:
        raise field_errors(errors)


def _saved(session: Session, card: Card) -> CardOut:
    session.commit()
    session.refresh(card)
    return CardOut.model_validate(card)


@router.post("", status_code=status.HTTP_201_CREATED)
def create_card(body: CardCreate, session: SessionDep) -> CardOut:
    fields = body.model_dump()
    errors = card_errors(fields)
    if session.get(Lesson, body.lesson_id) is None:
        errors.append(("lesson_id", "unknown lesson"))
    if errors:
        raise field_errors(errors)
    card = Card(**fields)
    session.add(card)
    return _saved(session, card)


@router.get("")
def list_cards(session: SessionDep, lesson_id: uuid.UUID | None = None) -> list[CardOut]:
    query = select(Card).order_by(Card.created_at, Card.id)
    if lesson_id is not None:
        query = query.where(Card.lesson_id == lesson_id)
    return [CardOut.model_validate(card) for card in session.scalars(query)]


@router.get("/{card_id}")
def get_card(card_id: uuid.UUID, session: SessionDep) -> CardOut:
    return CardOut.model_validate(_get(session, card_id))


@router.patch("/{card_id}")
def update_card(card_id: uuid.UUID, body: CardUpdate, session: SessionDep) -> CardOut:
    card = _get(session, card_id)
    changes = body.changes()
    merged = {name: getattr(card, name) for name in _RULE_FIELDS}
    merged.update(changes)
    _check(merged)
    for name, value in changes.items():
        setattr(card, name, value)
    return _saved(session, card)


@router.delete("/{card_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_card(card_id: uuid.UUID, session: SessionDep) -> Response:
    delete_or_conflict(session, _get(session, card_id), "card")
    return Response(status_code=status.HTTP_204_NO_CONTENT)
