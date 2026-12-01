"""News pipeline: ingest queue and LLM call log [FR-13, FR-14, NFR-01]

Revision ID: 0004
Revises: 0003
Create Date: 2026-12-01

Downgrade drops `llm_calls`, `ingest_items` and their enums: the queue and the
token log are lost; lessons the pipeline created stay.
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "0004"
down_revision: str | None = "0003"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

ENUMS: dict[str, tuple[str, ...]] = {
    "ingest_status": ("new", "scored", "drafted", "skipped", "failed"),
    "ingest_origin": ("webhook", "source"),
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


def _timestamp(name: str) -> sa.Column:
    return sa.Column(name, sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False)


def upgrade() -> None:
    bind = op.get_bind()
    for name, values in ENUMS.items():
        postgresql.ENUM(*values, name=name).create(bind, checkfirst=False)

    op.create_table(
        "ingest_items",
        _id(),
        sa.Column("origin", _enum("ingest_origin"), nullable=False),
        sa.Column("url", sa.Text(), nullable=False),
        sa.Column("canonical_url", sa.Text(), nullable=False),
        sa.Column("note", sa.Text(), nullable=True),
        sa.Column("title", sa.Text(), nullable=True),
        sa.Column("content_hash", sa.CHAR(64), nullable=True),
        sa.Column("text_chars", sa.Integer(), nullable=True),
        sa.Column(
            "status", _enum("ingest_status"), server_default=sa.text("'new'"), nullable=False
        ),
        sa.Column("relevance", sa.SmallInteger(), nullable=True),
        sa.Column("reason", sa.Text(), nullable=True),
        sa.Column("topic_slug", sa.Text(), nullable=True),
        sa.Column("lesson_id", postgresql.UUID(as_uuid=True), nullable=True),
        sa.Column("attempts", sa.Integer(), server_default=sa.text("0"), nullable=False),
        sa.Column("last_error", sa.Text(), nullable=True),
        sa.Column("processed_at", sa.DateTime(timezone=True), nullable=True),
        _timestamp("created_at"),
        _timestamp("updated_at"),
        sa.PrimaryKeyConstraint("id", name="pk_ingest_items"),
        sa.UniqueConstraint("canonical_url", name="uq_ingest_items_canonical_url"),
        sa.ForeignKeyConstraint(
            ["lesson_id"],
            ["lessons.id"],
            name="fk_ingest_items_lesson_id_lessons",
            ondelete="RESTRICT",
        ),
        sa.CheckConstraint("relevance BETWEEN 0 AND 10", name="ck_ingest_items_relevance_range"),
        sa.CheckConstraint("attempts >= 0", name="ck_ingest_items_attempts_nonnegative"),
        sa.CheckConstraint(
            "(status = 'drafted') = (lesson_id IS NOT NULL)",
            name="ck_ingest_items_drafted_has_lesson",
        ),
        sa.CheckConstraint(
            "char_length(url) BETWEEN 1 AND 2048", name="ck_ingest_items_url_length"
        ),
        sa.CheckConstraint("char_length(note) <= 500", name="ck_ingest_items_note_length"),
    )
    op.create_index("ix_ingest_items_status_created_at", "ingest_items", ["status", "created_at"])
    op.create_index("ix_ingest_items_content_hash", "ingest_items", ["content_hash"])
    op.create_index("ix_ingest_items_lesson_id", "ingest_items", ["lesson_id"])

    op.create_table(
        "llm_calls",
        _id(),
        sa.Column("item_id", postgresql.UUID(as_uuid=True), nullable=True),
        sa.Column("purpose", sa.Text(), nullable=False),
        sa.Column("provider", sa.Text(), nullable=False),
        sa.Column("model", sa.Text(), nullable=False),
        sa.Column("input_tokens", sa.Integer(), server_default=sa.text("0"), nullable=False),
        sa.Column("output_tokens", sa.Integer(), server_default=sa.text("0"), nullable=False),
        sa.Column("outcome", sa.Text(), nullable=False),
        sa.Column("error", sa.Text(), nullable=True),
        sa.Column("duration_ms", sa.Integer(), nullable=False),
        _timestamp("created_at"),
        sa.PrimaryKeyConstraint("id", name="pk_llm_calls"),
        sa.ForeignKeyConstraint(
            ["item_id"],
            ["ingest_items.id"],
            name="fk_llm_calls_item_id_ingest_items",
            ondelete="SET NULL",
        ),
        sa.CheckConstraint(
            "purpose IN ('score', 'draft', 'repair')", name="ck_llm_calls_purpose_known"
        ),
        sa.CheckConstraint(
            "outcome IN ('ok', 'invalid_output', 'error')", name="ck_llm_calls_outcome_known"
        ),
        sa.CheckConstraint("input_tokens >= 0", name="ck_llm_calls_input_tokens_nonnegative"),
        sa.CheckConstraint("output_tokens >= 0", name="ck_llm_calls_output_tokens_nonnegative"),
        sa.CheckConstraint("duration_ms >= 0", name="ck_llm_calls_duration_nonnegative"),
    )
    op.create_index("ix_llm_calls_created_at", "llm_calls", ["created_at"])


def downgrade() -> None:
    op.drop_index("ix_llm_calls_created_at", table_name="llm_calls")
    op.drop_table("llm_calls")
    op.drop_index("ix_ingest_items_lesson_id", table_name="ingest_items")
    op.drop_index("ix_ingest_items_content_hash", table_name="ingest_items")
    op.drop_index("ix_ingest_items_status_created_at", table_name="ingest_items")
    op.drop_table("ingest_items")
    bind = op.get_bind()
    for name in reversed(ENUMS):
        postgresql.ENUM(name=name).drop(bind, checkfirst=False)
