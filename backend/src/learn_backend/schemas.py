"""Pydantic v2 models at the API edge.

Request models forbid unknown fields, so read-only columns (ids, timestamps,
FSRS state) can never be written through the API. Update models accept a
subset of fields; an explicit null for a non-nullable field is a 422.
"""

import uuid
from datetime import datetime
from typing import Annotated, Any, ClassVar

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, model_validator

from learn_backend.models import TopicKind

SLUG_PATTERN = r"^[a-z0-9]+(-[a-z0-9]+)*$"
INT32_MAX = 2**31 - 1

Slug = Annotated[str, StringConstraints(pattern=SLUG_PATTERN, max_length=80)]
TopicName = Annotated[str, StringConstraints(min_length=1, max_length=120)]
Position = Annotated[int, Field(ge=0, le=INT32_MAX)]


class RequestModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class UpdateModel(RequestModel):
    """PATCH body: only the sent fields change; null only where the column allows it."""

    nullable_fields: ClassVar[frozenset[str]] = frozenset()

    @model_validator(mode="after")
    def _no_null_for_required(self) -> "UpdateModel":
        for name in self.model_fields_set:
            if getattr(self, name) is None and name not in self.nullable_fields:
                raise ValueError(f"{name} may not be null")
        return self

    def changes(self) -> dict[str, Any]:
        return self.model_dump(exclude_unset=True)


class ResponseModel(BaseModel):
    model_config = ConfigDict(from_attributes=True)


# Topics


class TopicCreate(RequestModel):
    slug: Slug
    name: TopicName
    kind: TopicKind
    position: Position = 0


class TopicUpdate(UpdateModel):
    slug: Slug | None = None
    name: TopicName | None = None
    kind: TopicKind | None = None
    position: Position | None = None


class TopicOut(ResponseModel):
    id: uuid.UUID
    slug: str
    name: str
    kind: TopicKind
    position: int
    created_at: datetime
    updated_at: datetime
