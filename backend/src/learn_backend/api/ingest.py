"""`POST /ingest` queues a URL for the news pipeline; item listing (FR-14).

The API only queues: it never fetches the URL and never calls a model
(SEC-03, NFR-01). The worker picks items up on its next run.
"""

import uuid
from typing import Annotated

from fastapi import Depends, Response, status
from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from learn_backend.api.deps import protected_router
from learn_backend.api.errors import get_or_404, is_unique_violation
from learn_backend.db import get_session
from learn_backend.models import IngestItem, IngestOrigin, IngestStatus
from learn_backend.pipeline.urls import canonical_url
from learn_backend.schemas import IngestCreate, IngestItemOut, IngestResult

router = protected_router("/ingest", "ingest")
SessionDep = Annotated[Session, Depends(get_session)]
MAX_LISTED = 200


def _by_canonical(session: Session, canonical: str) -> IngestItem | None:
    return session.scalar(select(IngestItem).where(IngestItem.canonical_url == canonical))


@router.post("", status_code=status.HTTP_201_CREATED)
def ingest(body: IngestCreate, response: Response, session: SessionDep) -> IngestResult:
    canonical = canonical_url(body.url)
    existing = _by_canonical(session, canonical)
    if existing is None:
        item = IngestItem(
            origin=IngestOrigin.webhook, url=body.url, canonical_url=canonical, note=body.note
        )
        session.add(item)
        try:
            session.commit()
        except IntegrityError as exc:
            session.rollback()
            if not is_unique_violation(exc):
                raise
            # Queued concurrently under the same canonical URL: answer like a repeat.
            existing = _by_canonical(session, canonical)
            if existing is None:
                raise
        else:
            session.refresh(item)
            return IngestResult(item=IngestItemOut.model_validate(item), created=True)
    response.status_code = status.HTTP_200_OK
    return IngestResult(item=IngestItemOut.model_validate(existing), created=False)


@router.get("/items")
def list_items(session: SessionDep, status: IngestStatus | None = None) -> list[IngestItemOut]:
    query = (
        select(IngestItem)
        .order_by(IngestItem.created_at.desc(), IngestItem.id.desc())
        .limit(MAX_LISTED)
    )
    if status is not None:
        query = query.where(IngestItem.status == status)
    return [IngestItemOut.model_validate(item) for item in session.scalars(query)]


@router.get("/items/{item_id}")
def get_item(item_id: uuid.UUID, session: SessionDep) -> IngestItemOut:
    return IngestItemOut.model_validate(get_or_404(session, IngestItem, item_id, "item"))
