"""Content schema: topics, lessons, cards (with FSRS state), reviews [FR-03, FR-04]

Revision ID: 0001
Revises:
Create Date: 2026-12-01
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "0001"
down_revision: str | None = None
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

ENUMS: dict[str, tuple[str, ...]] = {
    "topic_kind": ("phase", "tag"),
    "lesson_type": ("text", "image", "youtube", "link"),
    "lesson_status": ("inbox", "active", "archived"),
    "card_type": ("recall", "multiple_choice", "explain_back", "code", "image_occlusion"),
    "card_state": ("new", "learning", "review", "relearning"),
    "answer_mode": ("typed", "spoken", "choice"),
}


def _enum(name: str) -> postgresql.ENUM:
    return postgresql.ENUM(*ENUMS[name], name=name, create_type=False)


def _id() -> sa.Column:
    return sa.Column(
        "id",
        postgresql.UUID(as_uuid=True),
        server_default=sa.text("gen_random_uuid()"),
        nullable=False,
    )


def _timestamps() -> list[sa.Column]:
    return [
        sa.Column(
            "created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.Column(
            "updated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
    ]


def upgrade() -> None:
    bind = op.get_bind()
    for name, values in ENUMS.items():
        postgresql.ENUM(*values, name=name).create(bind, checkfirst=False)

    op.create_table(
        "topics",
        _id(),
        sa.Column("slug", sa.Text(), nullable=False),
        sa.Column("name", sa.Text(), nullable=False),
        sa.Column("kind", _enum("topic_kind"), nullable=False),
        sa.Column("position", sa.Integer(), server_default=sa.text("0"), nullable=False),
        *_timestamps(),
        sa.PrimaryKeyConstraint("id", name="pk_topics"),
        sa.UniqueConstraint("slug", name="uq_topics_slug"),
        sa.CheckConstraint(r"slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'", name="ck_topics_slug_format"),
        sa.CheckConstraint("char_length(name) BETWEEN 1 AND 120", name="ck_topics_name_length"),
    )

    op.create_table(
        "lessons",
        _id(),
        sa.Column("topic_id", postgresql.UUID(as_uuid=True), nullable=False),
        sa.Column("type", _enum("lesson_type"), nullable=False),
        sa.Column("title", sa.Text(), nullable=False),
        sa.Column("body_md", sa.Text(), nullable=True),
        sa.Column("media_url", sa.Text(), nullable=True),
        sa.Column("video_start_s", sa.Integer(), nullable=True),
        sa.Column("video_end_s", sa.Integer(), nullable=True),
        sa.Column("source_url", sa.Text(), nullable=True),
        sa.Column(
            "status", _enum("lesson_status"), server_default=sa.text("'inbox'"), nullable=False
        ),
        *_timestamps(),
        sa.PrimaryKeyConstraint("id", name="pk_lessons"),
        sa.ForeignKeyConstraint(
            ["topic_id"], ["topics.id"], name="fk_lessons_topic_id_topics", ondelete="RESTRICT"
        ),
        sa.CheckConstraint("char_length(title) BETWEEN 1 AND 200", name="ck_lessons_title_length"),
        sa.CheckConstraint("video_start_s >= 0", name="ck_lessons_video_start_nonnegative"),
        sa.CheckConstraint(
            "video_end_s > COALESCE(video_start_s, 0)", name="ck_lessons_video_end_after_start"
        ),
    )
    op.create_index("ix_lessons_status_topic_id", "lessons", ["status", "topic_id"])

    op.create_table(
        "cards",
        _id(),
        sa.Column("lesson_id", postgresql.UUID(as_uuid=True), nullable=False),
        sa.Column("type", _enum("card_type"), nullable=False),
        sa.Column("prompt", sa.Text(), nullable=False),
        sa.Column("answer", sa.Text(), nullable=True),
        sa.Column("explanation", sa.Text(), nullable=True),
        sa.Column("options", postgresql.JSONB(), nullable=True),
        sa.Column("stability", sa.Double(), nullable=True),
        sa.Column("difficulty", sa.Double(), nullable=True),
        sa.Column("due", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False),
        sa.Column("state", _enum("card_state"), server_default=sa.text("'new'"), nullable=False),
        sa.Column("reps", sa.Integer(), server_default=sa.text("0"), nullable=False),
        sa.Column("lapses", sa.Integer(), server_default=sa.text("0"), nullable=False),
        sa.Column("last_review", sa.DateTime(timezone=True), nullable=True),
        *_timestamps(),
        sa.PrimaryKeyConstraint("id", name="pk_cards"),
        sa.ForeignKeyConstraint(
            ["lesson_id"], ["lessons.id"], name="fk_cards_lesson_id_lessons", ondelete="RESTRICT"
        ),
        sa.CheckConstraint("char_length(prompt) > 0", name="ck_cards_prompt_nonempty"),
        sa.CheckConstraint("reps >= 0", name="ck_cards_reps_nonnegative"),
        sa.CheckConstraint("lapses >= 0", name="ck_cards_lapses_nonnegative"),
    )
    op.create_index("ix_cards_due", "cards", ["due"])
    op.create_index("ix_cards_lesson_id", "cards", ["lesson_id"])

    op.create_table(
        "reviews",
        _id(),
        sa.Column("card_id", postgresql.UUID(as_uuid=True), nullable=False),
        sa.Column("rating", sa.SmallInteger(), nullable=False),
        sa.Column("reviewed_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("duration_ms", sa.Integer(), nullable=False),
        sa.Column("answer_mode", _enum("answer_mode"), nullable=True),
        sa.Column("answer_text", sa.Text(), nullable=True),
        sa.Column("llm_grade", postgresql.JSONB(), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.PrimaryKeyConstraint("id", name="pk_reviews"),
        sa.ForeignKeyConstraint(
            ["card_id"], ["cards.id"], name="fk_reviews_card_id_cards", ondelete="RESTRICT"
        ),
        sa.CheckConstraint("rating BETWEEN 1 AND 4", name="ck_reviews_rating_range"),
        sa.CheckConstraint("duration_ms >= 0", name="ck_reviews_duration_nonnegative"),
    )
    op.create_index("ix_reviews_card_id_reviewed_at", "reviews", ["card_id", "reviewed_at"])


def downgrade() -> None:
    op.drop_index("ix_reviews_card_id_reviewed_at", table_name="reviews")
    op.drop_table("reviews")
    op.drop_index("ix_cards_lesson_id", table_name="cards")
    op.drop_index("ix_cards_due", table_name="cards")
    op.drop_table("cards")
    op.drop_index("ix_lessons_status_topic_id", table_name="lessons")
    op.drop_table("lessons")
    op.drop_table("topics")
    bind = op.get_bind()
    for name in reversed(ENUMS):
        postgresql.ENUM(name=name).drop(bind, checkfirst=False)
