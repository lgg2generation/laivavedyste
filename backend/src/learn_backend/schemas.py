"""Pydantic v2 models at the API edge.

Request models forbid unknown fields, so read-only columns (ids, timestamps,
FSRS state) can never be written through the API. Update models accept a
subset of fields; an explicit null for a non-nullable field is a 422.
"""

import uuid
from datetime import UTC, date, datetime
from typing import Annotated, Any, ClassVar, Literal
from urllib.parse import urlsplit

from pydantic import (
    AfterValidator,
    AwareDatetime,
    BaseModel,
    ConfigDict,
    Field,
    StringConstraints,
    field_validator,
    model_validator,
)

from learn_backend.content_rules import (
    MAX_BODY_MD,
    MAX_CARD_TEXT,
    MAX_OPTION,
    MAX_TITLE,
    MAX_URL_LENGTH,
)
from learn_backend.grading.prompts import MAX_ANSWER_TEXT, suggested_rating
from learn_backend.models import (
    AnswerMode,
    CardState,
    CardType,
    Grade,
    IngestOrigin,
    IngestStatus,
    LessonStatus,
    LessonType,
    TopicKind,
)
from learn_backend.pipeline.urls import canonical_url

SLUG_PATTERN = r"^[a-z0-9]+(-[a-z0-9]+)*$"
INT32_MAX = 2**31 - 1

Slug = Annotated[str, StringConstraints(pattern=SLUG_PATTERN, max_length=80)]
TopicName = Annotated[str, StringConstraints(min_length=1, max_length=120)]
Position = Annotated[int, Field(ge=0, le=INT32_MAX)]
Int32 = Annotated[int, Field(ge=-INT32_MAX, le=INT32_MAX)]
Url = Annotated[str, StringConstraints(max_length=MAX_URL_LENGTH)]
Title = Annotated[str, StringConstraints(min_length=1, max_length=MAX_TITLE)]
Markdown = Annotated[str, StringConstraints(max_length=MAX_BODY_MD)]


def _no_nul(value: str) -> str:
    """Postgres `text` cannot store NUL; reject it as a 422 instead of a 500."""
    if "\x00" in value:
        raise ValueError("must not contain a NUL character")
    return value


CardText = Annotated[str, StringConstraints(max_length=MAX_CARD_TEXT), AfterValidator(_no_nul)]
Option = Annotated[str, StringConstraints(max_length=MAX_OPTION)]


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


# Lessons


class LessonCreate(RequestModel):
    topic_id: uuid.UUID
    type: LessonType
    title: Title
    body_md: Markdown | None = None
    media_url: Url | None = None
    video_start_s: Int32 | None = None
    video_end_s: Int32 | None = None
    source_url: Url | None = None
    # New content waits in the inbox; seed import (FR-17) may create it active.
    status: Literal["inbox", "active"] = "inbox"


class LessonUpdate(UpdateModel):
    """`type` is immutable, so it is not a field here (sending it is a 422)."""

    nullable_fields: ClassVar[frozenset[str]] = frozenset(
        {"body_md", "media_url", "video_start_s", "video_end_s", "source_url"}
    )

    topic_id: uuid.UUID | None = None
    title: Title | None = None
    body_md: Markdown | None = None
    media_url: Url | None = None
    video_start_s: Int32 | None = None
    video_end_s: Int32 | None = None
    source_url: Url | None = None
    status: LessonStatus | None = None


class LessonOut(ResponseModel):
    id: uuid.UUID
    topic_id: uuid.UUID
    type: LessonType
    title: str
    body_md: str | None
    media_url: str | None
    video_start_s: int | None
    video_end_s: int | None
    source_url: str | None
    status: LessonStatus
    position: int
    created_at: datetime
    updated_at: datetime


# Cards


class CardCreate(RequestModel):
    """FSRS fields are not accepted here (extra="forbid"); only POST /reviews writes them."""

    lesson_id: uuid.UUID
    type: CardType
    prompt: CardText
    answer: CardText | None = None
    explanation: CardText | None = None
    options: list[Option] | None = None


class CardUpdate(UpdateModel):
    """`type`, `lesson_id` and the FSRS fields cannot be changed (sending them is a 422)."""

    nullable_fields: ClassVar[frozenset[str]] = frozenset({"answer", "explanation", "options"})

    prompt: CardText | None = None
    answer: CardText | None = None
    explanation: CardText | None = None
    options: list[Option] | None = None


class CardOut(ResponseModel):
    id: uuid.UUID
    lesson_id: uuid.UUID
    type: CardType
    prompt: str
    answer: str | None
    explanation: str | None
    options: list[str] | None
    stability: float | None
    difficulty: float | None
    due: datetime
    state: CardState
    step: int | None
    reps: int
    lapses: int
    last_review: datetime | None
    created_at: datetime
    updated_at: datetime


# Reviews

# Earliest accepted review time: a fixed epoch, so old offline reviews never expire.
REVIEW_EPOCH = datetime(2020, 1, 1, tzinfo=UTC)

Rating = Annotated[int, Field(ge=1, le=4)]
DurationMs = Annotated[int, Field(ge=0, le=86_400_000)]


class ReviewCreate(RequestModel):
    """One answer. `id` is client-generated (idempotency key for offline sync);
    `reviewed_at` is the client's time of the answer and drives the schedule."""

    id: uuid.UUID
    card_id: uuid.UUID
    rating: Rating
    reviewed_at: AwareDatetime
    duration_ms: DurationMs
    answer_mode: AnswerMode | None = None
    answer_text: CardText | None = None

    @field_validator("reviewed_at")
    @classmethod
    def _not_before_epoch(cls, value: datetime) -> datetime:
        if value < REVIEW_EPOCH:
            raise ValueError("must not be before 2020-01-01T00:00:00Z")
        return value


class ReviewOut(ResponseModel):
    id: uuid.UUID
    card_id: uuid.UUID
    rating: int
    reviewed_at: datetime
    duration_ms: int
    answer_mode: AnswerMode | None
    answer_text: str | None
    too_fast: bool
    applied: bool
    created_at: datetime


class ReviewResult(BaseModel):
    review: ReviewOut
    card: CardOut


# Explain-it-back grades (FR-24)


def _not_blank(value: str) -> str:
    if not value.strip():
        raise ValueError("must not be blank")
    return value


GradeAnswer = Annotated[
    str,
    StringConstraints(min_length=1, max_length=MAX_ANSWER_TEXT),
    AfterValidator(_no_nul),
    AfterValidator(_not_blank),
]


class GradeCreate(RequestModel):
    """`review_id` is the client-generated id the answer's review will have."""

    review_id: uuid.UUID
    card_id: uuid.UUID
    answer_text: GradeAnswer
    answer_mode: Literal["typed", "spoken"]


class GradeOut(BaseModel):
    """Exactly these fields; the score only suggests a rating, Edgar's tap sets it."""

    review_id: uuid.UUID
    card_id: uuid.UUID
    status: Literal["pending", "grading", "done", "failed"]
    score: int | None
    suggested_rating: int | None
    missing_points: list[str] | None
    feedback: str | None
    error: Literal["invalid_output", "provider_error", "budget"] | None

    @classmethod
    def of(cls, grade: Grade) -> "GradeOut":
        done = grade.status == "done"
        return cls(
            review_id=grade.review_id,
            card_id=grade.card_id,
            status=grade.status,
            score=grade.score if done else None,
            suggested_rating=suggested_rating(grade.score) if done else None,
            missing_points=list(grade.missing_points) if done else None,
            feedback=grade.feedback if done else None,
            error=grade.error if grade.status == "failed" else None,
        )


# Today's session (FR-01)


class NewLessonOut(BaseModel):
    lesson: LessonOut
    cards: list[CardOut]


class SessionOut(BaseModel):
    date: date
    tz: str
    day_start: datetime
    day_end: datetime
    reviews_due_total: int
    reviews_done_today: int
    # SESSION_MAX_REVIEWS in effect, so the app applies the same limit offline (FR-19).
    max_reviews: int
    reviews: list[CardOut]
    new_lesson: NewLessonOut | None


# News ingest (FR-14)

MAX_INGEST_NOTE = 500
IngestNote = Annotated[str, StringConstraints(max_length=MAX_INGEST_NOTE), AfterValidator(_no_nul)]


def _ingest_url(value: str) -> str:
    """http(s) with a host and no user info; the API never fetches it (SEC-03)."""
    try:
        parts = urlsplit(value)
        parts.port  # noqa: B018 - raises ValueError for a malformed port
    except ValueError:
        raise ValueError("must be an http(s) URL") from None
    if parts.scheme.lower() not in ("http", "https") or not parts.hostname:
        raise ValueError("must be an http(s) URL with a host")
    if parts.username is not None or parts.password is not None or "@" in parts.netloc:
        raise ValueError("must not contain user info")
    if any(char.isspace() or ord(char) < 32 for char in value):
        raise ValueError("must not contain whitespace or control characters")
    canonical_url(value)  # raises ValueError for a host that is not a valid name
    return value


IngestUrl = Annotated[
    str,
    StringConstraints(min_length=1, max_length=MAX_URL_LENGTH),
    AfterValidator(_no_nul),
    AfterValidator(_ingest_url),
]


class IngestCreate(RequestModel):
    url: IngestUrl
    note: IngestNote | None = None


class IngestItemOut(ResponseModel):
    id: uuid.UUID
    origin: IngestOrigin
    url: str
    canonical_url: str
    note: str | None
    title: str | None
    status: IngestStatus
    relevance: int | None
    reason: str | None
    topic_slug: str | None
    lesson_id: uuid.UUID | None
    attempts: int
    last_error: str | None
    created_at: datetime
    updated_at: datetime
    processed_at: datetime | None


class IngestResult(BaseModel):
    item: IngestItemOut
    created: bool


# Inbox (FR-11)


class InboxIngestOut(BaseModel):
    item_id: uuid.UUID
    url: str
    relevance: int | None
    reason: str | None


class InboxEntryOut(BaseModel):
    lesson: LessonOut
    cards: list[CardOut]
    # The news item the lesson was drafted from; null for lessons created by hand.
    ingest: InboxIngestOut | None
