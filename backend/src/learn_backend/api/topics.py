"""Topics CRUD (FR-03)."""

import uuid
from typing import Annotated

from fastapi import Depends, Response, status
from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from learn_backend.api.deps import protected_router
from learn_backend.api.errors import conflict, delete_or_conflict, is_unique_violation, not_found
from learn_backend.db import get_session
from learn_backend.models import Topic
from learn_backend.schemas import TopicCreate, TopicOut, TopicUpdate

router = protected_router("/topics", "topics")
SessionDep = Annotated[Session, Depends(get_session)]


def _get(session: Session, topic_id: uuid.UUID) -> Topic:
    topic = session.get(Topic, topic_id)
    if topic is None:
        raise not_found("topic")
    return topic


def _commit(session: Session, topic: Topic) -> TopicOut:
    try:
        session.commit()
    except IntegrityError as exc:
        session.rollback()
        if is_unique_violation(exc):
            raise conflict("a topic with this slug already exists") from None
        raise
    session.refresh(topic)
    return TopicOut.model_validate(topic)


@router.post("", status_code=status.HTTP_201_CREATED)
def create_topic(body: TopicCreate, session: SessionDep) -> TopicOut:
    topic = Topic(**body.model_dump())
    session.add(topic)
    return _commit(session, topic)


@router.get("")
def list_topics(session: SessionDep) -> list[TopicOut]:
    topics = session.scalars(select(Topic).order_by(Topic.position, Topic.slug))
    return [TopicOut.model_validate(t) for t in topics]


@router.get("/{topic_id}")
def get_topic(topic_id: uuid.UUID, session: SessionDep) -> TopicOut:
    return TopicOut.model_validate(_get(session, topic_id))


@router.patch("/{topic_id}")
def update_topic(topic_id: uuid.UUID, body: TopicUpdate, session: SessionDep) -> TopicOut:
    topic = _get(session, topic_id)
    for field, value in body.changes().items():
        setattr(topic, field, value)
    return _commit(session, topic)


@router.delete("/{topic_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_topic(topic_id: uuid.UUID, session: SessionDep) -> Response:
    delete_or_conflict(session, _get(session, topic_id), "topic")
    return Response(status_code=status.HTTP_204_NO_CONTENT)
