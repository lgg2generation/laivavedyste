"""SQLAlchemy 2 mapped classes for the content schema (FR-03, FR-04).

Mirrors Alembic revisions 0001-0008; `tests/db/test_fr04_schema.py` checks that the
migrated database and this metadata do not drift apart.
"""

import enum
import uuid
from datetime import datetime

from sqlalchemy import (
    CHAR,
    Boolean,
    CheckConstraint,
    DateTime,
    Double,
    Enum,
    ForeignKey,
    Index,
    Integer,
    MetaData,
    SmallInteger,
    Text,
    func,
    text,
)
from sqlalchemy.dialects.postgresql import JSONB, UUID
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column

NAMING_CONVENTION = {
    "ix": "ix_%(table_name)s_%(column_0_N_name)s",
    "uq": "uq_%(table_name)s_%(column_0_name)s",
    "ck": "ck_%(table_name)s_%(constraint_name)s",
    "fk": "fk_%(table_name)s_%(column_0_name)s_%(referred_table_name)s",
    "pk": "pk_%(table_name)s",
}


class Base(DeclarativeBase):
    metadata = MetaData(naming_convention=NAMING_CONVENTION)


class TopicKind(enum.StrEnum):
    phase = "phase"
    tag = "tag"


class LessonType(enum.StrEnum):
    text = "text"
    image = "image"
    youtube = "youtube"
    link = "link"


class LessonStatus(enum.StrEnum):
    inbox = "inbox"
    active = "active"
    archived = "archived"


class CardType(enum.StrEnum):
    recall = "recall"
    multiple_choice = "multiple_choice"
    explain_back = "explain_back"
    code = "code"
    image_occlusion = "image_occlusion"


class CardState(enum.StrEnum):
    new = "new"
    learning = "learning"
    review = "review"
    relearning = "relearning"


class AnswerMode(enum.StrEnum):
    typed = "typed"
    spoken = "spoken"
    choice = "choice"


def _pg_enum(cls: type[enum.Enum], name: str) -> Enum:
    return Enum(cls, name=name, values_callable=lambda members: [m.value for m in members])


def _uuid_pk() -> Mapped[uuid.UUID]:
    return mapped_column(
        UUID(as_uuid=True), primary_key=True, server_default=text("gen_random_uuid()")
    )


def _created_at() -> Mapped[datetime]:
    return mapped_column(DateTime(timezone=True), nullable=False, server_default=func.now())


def _updated_at() -> Mapped[datetime]:
    return mapped_column(
        DateTime(timezone=True), nullable=False, server_default=func.now(), onupdate=func.now()
    )


class Topic(Base):
    __tablename__ = "topics"
    __table_args__ = (
        CheckConstraint(r"slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'", name="slug_format"),
        CheckConstraint("char_length(name) BETWEEN 1 AND 120", name="name_length"),
    )

    id: Mapped[uuid.UUID] = _uuid_pk()
    slug: Mapped[str] = mapped_column(Text, nullable=False, unique=True)
    name: Mapped[str] = mapped_column(Text, nullable=False)
    kind: Mapped[TopicKind] = mapped_column(_pg_enum(TopicKind, "topic_kind"), nullable=False)
    position: Mapped[int] = mapped_column(Integer, nullable=False, server_default=text("0"))
    created_at: Mapped[datetime] = _created_at()
    updated_at: Mapped[datetime] = _updated_at()


class Lesson(Base):
    __tablename__ = "lessons"
    __table_args__ = (
        CheckConstraint("char_length(title) BETWEEN 1 AND 200", name="title_length"),
        CheckConstraint("video_start_s >= 0", name="video_start_nonnegative"),
        CheckConstraint("video_end_s > COALESCE(video_start_s, 0)", name="video_end_after_start"),
        CheckConstraint("position >= 0", name="position_nonnegative"),
        CheckConstraint(r"digest_week ~ '^[0-9]{4}-W[0-9]{2}$'", name="digest_week_format"),
        Index("ix_lessons_status_topic_id", "status", "topic_id"),
    )

    id: Mapped[uuid.UUID] = _uuid_pk()
    topic_id: Mapped[uuid.UUID] = mapped_column(
        UUID(as_uuid=True), ForeignKey("topics.id", ondelete="RESTRICT"), nullable=False
    )
    type: Mapped[LessonType] = mapped_column(_pg_enum(LessonType, "lesson_type"), nullable=False)
    title: Mapped[str] = mapped_column(Text, nullable=False)
    body_md: Mapped[str | None] = mapped_column(Text)
    media_url: Mapped[str | None] = mapped_column(Text)
    video_start_s: Mapped[int | None] = mapped_column(Integer)
    video_end_s: Mapped[int | None] = mapped_column(Integer)
    source_url: Mapped[str | None] = mapped_column(Text)
    status: Mapped[LessonStatus] = mapped_column(
        _pg_enum(LessonStatus, "lesson_status"), nullable=False, server_default=text("'inbox'")
    )
    # Order within the topic; seed lessons use their file number (FR-03, FR-17).
    position: Mapped[int] = mapped_column(Integer, nullable=False, server_default=text("0"))
    # Stable key of a seeded lesson, `<set>/<lesson-key>`; never exposed by the API (FR-17).
    seed_key: Mapped[str | None] = mapped_column(Text, unique=True)
    # ISO week of a weekly digest of skipped items, e.g. `2026-W49`; one per week (FR-21).
    digest_week: Mapped[str | None] = mapped_column(Text, unique=True)
    created_at: Mapped[datetime] = _created_at()
    updated_at: Mapped[datetime] = _updated_at()


class Card(Base):
    __tablename__ = "cards"
    __table_args__ = (
        CheckConstraint("char_length(prompt) > 0", name="prompt_nonempty"),
        CheckConstraint("reps >= 0", name="reps_nonnegative"),
        CheckConstraint("lapses >= 0", name="lapses_nonnegative"),
        CheckConstraint("step IS NULL OR step >= 0", name="step_nonnegative"),
        CheckConstraint(
            "(state IN ('learning', 'relearning')) = (step IS NOT NULL)",
            name="step_matches_state",
        ),
        Index("ix_cards_due", "due"),
        Index("ix_cards_lesson_id", "lesson_id"),
    )

    id: Mapped[uuid.UUID] = _uuid_pk()
    lesson_id: Mapped[uuid.UUID] = mapped_column(
        UUID(as_uuid=True), ForeignKey("lessons.id", ondelete="RESTRICT"), nullable=False
    )
    type: Mapped[CardType] = mapped_column(_pg_enum(CardType, "card_type"), nullable=False)
    prompt: Mapped[str] = mapped_column(Text, nullable=False)
    answer: Mapped[str | None] = mapped_column(Text)
    explanation: Mapped[str | None] = mapped_column(Text)
    options: Mapped[list[str] | None] = mapped_column(JSONB(none_as_null=True))
    # Stable key of a seeded card, `<set>/<lesson-key>/<card-key>` (FR-17).
    seed_key: Mapped[str | None] = mapped_column(Text, unique=True)
    # FSRS state: read-only through the API; written only by POST /reviews (FR-02).
    stability: Mapped[float | None] = mapped_column(Double)
    difficulty: Mapped[float | None] = mapped_column(Double)
    due: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), nullable=False, server_default=func.now()
    )
    state: Mapped[CardState] = mapped_column(
        _pg_enum(CardState, "card_state"), nullable=False, server_default=text("'new'")
    )
    # Learning/relearning step; set exactly when state is learning or relearning.
    step: Mapped[int | None] = mapped_column(Integer)
    reps: Mapped[int] = mapped_column(Integer, nullable=False, server_default=text("0"))
    lapses: Mapped[int] = mapped_column(Integer, nullable=False, server_default=text("0"))
    last_review: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    created_at: Mapped[datetime] = _created_at()
    updated_at: Mapped[datetime] = _updated_at()


class Review(Base):
    __tablename__ = "reviews"
    __table_args__ = (
        CheckConstraint("rating BETWEEN 1 AND 4", name="rating_range"),
        CheckConstraint("duration_ms >= 0", name="duration_nonnegative"),
        Index("ix_reviews_card_id_reviewed_at", "card_id", "reviewed_at"),
        # GET /reviews?since= pages by (created_at, id) for the app's sync (FR-19).
        Index("ix_reviews_created_at", "created_at", "id"),
    )

    id: Mapped[uuid.UUID] = _uuid_pk()
    card_id: Mapped[uuid.UUID] = mapped_column(
        UUID(as_uuid=True), ForeignKey("cards.id", ondelete="RESTRICT"), nullable=False
    )
    rating: Mapped[int] = mapped_column(SmallInteger, nullable=False)
    reviewed_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    duration_ms: Mapped[int] = mapped_column(Integer, nullable=False)
    answer_mode: Mapped[AnswerMode | None] = mapped_column(_pg_enum(AnswerMode, "answer_mode"))
    answer_text: Mapped[str | None] = mapped_column(Text)
    # duration_ms < MIN_COUNTED_DURATION_MS at the time of the review (FR-07 decides what counts).
    too_fast: Mapped[bool] = mapped_column(Boolean, nullable=False, server_default=text("false"))
    # False for a late review stored as history without changing the card.
    applied: Mapped[bool] = mapped_column(Boolean, nullable=False, server_default=text("true"))
    created_at: Mapped[datetime] = _created_at()


# News pipeline (FR-13, FR-14, NFR-01)


class IngestStatus(enum.StrEnum):
    new = "new"
    scored = "scored"
    drafted = "drafted"
    skipped = "skipped"
    failed = "failed"


class IngestOrigin(enum.StrEnum):
    webhook = "webhook"
    source = "source"


class SourceKind(enum.StrEnum):
    feed = "feed"  # RSS 2.0 or Atom (GitHub releases.atom, YouTube channel feeds)
    hn = "hn"  # Hacker News front page, Algolia JSON
    arxiv = "arxiv"  # arXiv Atom API


class Source(Base):
    """A news source from backend/sources.json, synced by slug (FR-20). Never deleted:
    a source removed from the file is disabled, and its items keep `source_id`."""

    __tablename__ = "sources"
    __table_args__ = (
        CheckConstraint(r"slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'", name="slug_format"),
        CheckConstraint("char_length(url) BETWEEN 1 AND 2048", name="url_length"),
        CheckConstraint("poll_interval_hours BETWEEN 1 AND 168", name="poll_interval_range"),
        CheckConstraint("consecutive_failures >= 0", name="failures_nonnegative"),
        CheckConstraint("char_length(last_error) <= 500", name="last_error_length"),
    )

    id: Mapped[uuid.UUID] = _uuid_pk()
    slug: Mapped[str] = mapped_column(Text, nullable=False, unique=True)
    kind: Mapped[SourceKind] = mapped_column(_pg_enum(SourceKind, "source_kind"), nullable=False)
    url: Mapped[str] = mapped_column(Text, nullable=False)
    enabled: Mapped[bool] = mapped_column(Boolean, nullable=False, server_default=text("true"))
    # Case-insensitive substrings; empty = every entry (FR-20).
    keywords: Mapped[list[str]] = mapped_column(
        JSONB, nullable=False, server_default=text("'[]'::jsonb")
    )
    topic_hint: Mapped[str | None] = mapped_column(Text)
    poll_interval_hours: Mapped[int] = mapped_column(
        Integer, nullable=False, server_default=text("6")
    )
    last_polled_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    last_error: Mapped[str | None] = mapped_column(Text)
    consecutive_failures: Mapped[int] = mapped_column(
        Integer, nullable=False, server_default=text("0")
    )
    # Stored for a later conditional GET; not sent yet.
    etag: Mapped[str | None] = mapped_column(Text)
    last_modified: Mapped[str | None] = mapped_column(Text)
    created_at: Mapped[datetime] = _created_at()
    updated_at: Mapped[datetime] = _updated_at()


class IngestItem(Base):
    """One queued article, identified by its canonical URL (FR-14)."""

    __tablename__ = "ingest_items"
    __table_args__ = (
        CheckConstraint("relevance BETWEEN 0 AND 10", name="relevance_range"),
        CheckConstraint("attempts >= 0", name="attempts_nonnegative"),
        CheckConstraint(
            "(status = 'drafted') = (lesson_id IS NOT NULL)", name="drafted_has_lesson"
        ),
        CheckConstraint("char_length(url) BETWEEN 1 AND 2048", name="url_length"),
        CheckConstraint("char_length(note) <= 500", name="note_length"),
        CheckConstraint("char_length(feed_summary) <= 5000", name="feed_summary_length"),
        CheckConstraint(
            "(origin = 'source') = (source_id IS NOT NULL)", name="origin_matches_source"
        ),
        Index("ix_ingest_items_status_created_at", "status", "created_at"),
        Index("ix_ingest_items_source_id", "source_id"),
        Index("ix_ingest_items_content_hash", "content_hash"),
        Index("ix_ingest_items_lesson_id", "lesson_id"),
    )

    id: Mapped[uuid.UUID] = _uuid_pk()
    origin: Mapped[IngestOrigin] = mapped_column(
        _pg_enum(IngestOrigin, "ingest_origin"), nullable=False
    )
    url: Mapped[str] = mapped_column(Text, nullable=False)
    canonical_url: Mapped[str] = mapped_column(Text, nullable=False, unique=True)
    note: Mapped[str | None] = mapped_column(Text)
    title: Mapped[str | None] = mapped_column(Text)
    # sha256 of the normalised extracted text (design §5).
    content_hash: Mapped[str | None] = mapped_column(CHAR(64))
    text_chars: Mapped[int | None] = mapped_column(Integer)
    status: Mapped[IngestStatus] = mapped_column(
        _pg_enum(IngestStatus, "ingest_status"), nullable=False, server_default=text("'new'")
    )
    relevance: Mapped[int | None] = mapped_column(SmallInteger)
    # Score reason, or why the item was skipped or failed.
    reason: Mapped[str | None] = mapped_column(Text)
    topic_slug: Mapped[str | None] = mapped_column(Text)
    lesson_id: Mapped[uuid.UUID | None] = mapped_column(
        UUID(as_uuid=True), ForeignKey("lessons.id", ondelete="RESTRICT")
    )
    # The source that queued it (origin `source` only) and the entry's summary, tags
    # stripped: the article text when the page yields too little (FR-13, FR-20).
    source_id: Mapped[uuid.UUID | None] = mapped_column(
        UUID(as_uuid=True), ForeignKey("sources.id", ondelete="RESTRICT")
    )
    feed_summary: Mapped[str | None] = mapped_column(Text)
    attempts: Mapped[int] = mapped_column(Integer, nullable=False, server_default=text("0"))
    last_error: Mapped[str | None] = mapped_column(Text)
    processed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    created_at: Mapped[datetime] = _created_at()
    updated_at: Mapped[datetime] = _updated_at()


class LlmCall(Base):
    """One model call: tokens and outcome, never prompt text or the key (NFR-01)."""

    __tablename__ = "llm_calls"
    __table_args__ = (
        CheckConstraint("purpose IN ('score', 'draft', 'repair', 'grade')", name="purpose_known"),
        CheckConstraint("outcome IN ('ok', 'invalid_output', 'error')", name="outcome_known"),
        CheckConstraint("input_tokens >= 0", name="input_tokens_nonnegative"),
        CheckConstraint("output_tokens >= 0", name="output_tokens_nonnegative"),
        CheckConstraint("duration_ms >= 0", name="duration_nonnegative"),
        Index("ix_llm_calls_created_at", "created_at"),
    )

    id: Mapped[uuid.UUID] = _uuid_pk()
    item_id: Mapped[uuid.UUID | None] = mapped_column(
        UUID(as_uuid=True), ForeignKey("ingest_items.id", ondelete="SET NULL")
    )
    purpose: Mapped[str] = mapped_column(Text, nullable=False)
    provider: Mapped[str] = mapped_column(Text, nullable=False)
    model: Mapped[str] = mapped_column(Text, nullable=False)
    input_tokens: Mapped[int] = mapped_column(Integer, nullable=False, server_default=text("0"))
    output_tokens: Mapped[int] = mapped_column(Integer, nullable=False, server_default=text("0"))
    outcome: Mapped[str] = mapped_column(Text, nullable=False)
    error: Mapped[str | None] = mapped_column(Text)
    duration_ms: Mapped[int] = mapped_column(Integer, nullable=False)
    created_at: Mapped[datetime] = _created_at()


# Explain-it-back grading (FR-24)


class Grade(Base):
    """A model's grade of one explanation, keyed by the answer's client-generated review
    id. No foreign key to `reviews`: a live grade is written before its review exists.
    A grade only suggests a rating; it never changes a review or a card (FR-24, SEC-01)."""

    __tablename__ = "grades"
    __table_args__ = (
        CheckConstraint("char_length(answer_text) BETWEEN 1 AND 4000", name="answer_text_length"),
        CheckConstraint("source IN ('live', 'late')", name="source_known"),
        CheckConstraint("answer_mode IN ('typed', 'spoken')", name="answer_mode_known"),
        CheckConstraint("status IN ('pending', 'grading', 'done', 'failed')", name="status_known"),
        CheckConstraint("score BETWEEN 0 AND 3", name="score_range"),
        CheckConstraint(
            "error IN ('invalid_output', 'provider_error', 'budget')", name="error_known"
        ),
        CheckConstraint("attempts >= 0", name="attempts_nonnegative"),
        # A result exactly when done; any other status holds none of it.
        CheckConstraint(
            "CASE WHEN status = 'done' "
            "THEN score IS NOT NULL AND missing_points IS NOT NULL AND feedback IS NOT NULL "
            "ELSE score IS NULL AND missing_points IS NULL AND feedback IS NULL END",
            name="done_has_result",
        ),
        CheckConstraint("(status = 'failed') = (error IS NOT NULL)", name="failed_has_error"),
        # The grader's claim order (live before late, oldest first) and the API's live-queue
        # count (status IN pending/grading AND source = live) both filter on status, source.
        Index(
            "ix_grades_status_source_created_at_review_id",
            "status",
            "source",
            "created_at",
            "review_id",
        ),
        Index("ix_grades_card_id", "card_id"),
    )

    review_id: Mapped[uuid.UUID] = mapped_column(UUID(as_uuid=True), primary_key=True)
    card_id: Mapped[uuid.UUID] = mapped_column(
        UUID(as_uuid=True), ForeignKey("cards.id", ondelete="CASCADE"), nullable=False
    )
    answer_text: Mapped[str] = mapped_column(Text, nullable=False)
    # `live` from POST /grades, `late` from POST /reviews of an answer recorded offline.
    source: Mapped[str] = mapped_column(Text, nullable=False)
    answer_mode: Mapped[AnswerMode] = mapped_column(
        _pg_enum(AnswerMode, "answer_mode"), nullable=False
    )
    status: Mapped[str] = mapped_column(Text, nullable=False, server_default=text("'pending'"))
    score: Mapped[int | None] = mapped_column(SmallInteger)
    missing_points: Mapped[list[str] | None] = mapped_column(JSONB(none_as_null=True))
    feedback: Mapped[str | None] = mapped_column(Text)
    error: Mapped[str | None] = mapped_column(Text)
    attempts: Mapped[int] = mapped_column(Integer, nullable=False, server_default=text("0"))
    claimed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    graded_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    created_at: Mapped[datetime] = _created_at()
