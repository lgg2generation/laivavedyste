"""News sources, feed summaries and weekly digests [FR-20, FR-21]

Revision ID: 0007
Revises: 0006
Create Date: 2026-12-01

Adds `sources` (synced from backend/sources.json), `ingest_items.source_id` and
`feed_summary` with the check that origin `source` items name their source, and
`lessons.digest_week`. Before this revision only `POST /ingest` queued items
(origin `webhook`), so the check holds for existing rows.

Downgrade drops the columns, the table and its enum: source links and feed
summaries are lost; digest lessons stay as ordinary inbox lessons.
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "0007"
down_revision: str | None = "0006"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

SOURCE_KINDS = ("feed", "hn", "arxiv")


def _timestamp(name: str) -> sa.Column:
    return sa.Column(name, sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False)


def upgrade() -> None:
    postgresql.ENUM(*SOURCE_KINDS, name="source_kind").create(op.get_bind(), checkfirst=False)

    op.create_table(
        "sources",
        sa.Column(
            "id",
            postgresql.UUID(as_uuid=True),
            server_default=sa.text("gen_random_uuid()"),
            nullable=False,
        ),
        sa.Column("slug", sa.Text(), nullable=False),
        sa.Column(
            "kind",
            postgresql.ENUM(*SOURCE_KINDS, name="source_kind", create_type=False),
            nullable=False,
        ),
        sa.Column("url", sa.Text(), nullable=False),
        sa.Column("enabled", sa.Boolean(), server_default=sa.text("true"), nullable=False),
        sa.Column(
            "keywords",
            postgresql.JSONB(),
            server_default=sa.text("'[]'::jsonb"),
            nullable=False,
        ),
        sa.Column("topic_hint", sa.Text(), nullable=True),
        sa.Column("poll_interval_hours", sa.Integer(), server_default=sa.text("6"), nullable=False),
        sa.Column("last_polled_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("last_error", sa.Text(), nullable=True),
        sa.Column(
            "consecutive_failures", sa.Integer(), server_default=sa.text("0"), nullable=False
        ),
        sa.Column("etag", sa.Text(), nullable=True),
        sa.Column("last_modified", sa.Text(), nullable=True),
        _timestamp("created_at"),
        _timestamp("updated_at"),
        sa.PrimaryKeyConstraint("id", name="pk_sources"),
        sa.UniqueConstraint("slug", name="uq_sources_slug"),
        sa.CheckConstraint(r"slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'", name="ck_sources_slug_format"),
        sa.CheckConstraint("char_length(url) BETWEEN 1 AND 2048", name="ck_sources_url_length"),
        sa.CheckConstraint(
            "poll_interval_hours BETWEEN 1 AND 168", name="ck_sources_poll_interval_range"
        ),
        sa.CheckConstraint("consecutive_failures >= 0", name="ck_sources_failures_nonnegative"),
        sa.CheckConstraint("char_length(last_error) <= 500", name="ck_sources_last_error_length"),
    )

    op.add_column(
        "ingest_items", sa.Column("source_id", postgresql.UUID(as_uuid=True), nullable=True)
    )
    op.add_column("ingest_items", sa.Column("feed_summary", sa.Text(), nullable=True))
    op.create_foreign_key(
        "fk_ingest_items_source_id_sources",
        "ingest_items",
        "sources",
        ["source_id"],
        ["id"],
        ondelete="RESTRICT",
    )
    op.create_index("ix_ingest_items_source_id", "ingest_items", ["source_id"])
    op.create_check_constraint(
        "ck_ingest_items_feed_summary_length",
        "ingest_items",
        "char_length(feed_summary) <= 5000",
    )
    op.create_check_constraint(
        "ck_ingest_items_origin_matches_source",
        "ingest_items",
        "(origin = 'source') = (source_id IS NOT NULL)",
    )

    op.add_column("lessons", sa.Column("digest_week", sa.Text(), nullable=True))
    op.create_unique_constraint("uq_lessons_digest_week", "lessons", ["digest_week"])
    op.create_check_constraint(
        "ck_lessons_digest_week_format", "lessons", r"digest_week ~ '^[0-9]{4}-W[0-9]{2}$'"
    )


def downgrade() -> None:
    op.drop_constraint("ck_lessons_digest_week_format", "lessons", type_="check")
    op.drop_constraint("uq_lessons_digest_week", "lessons", type_="unique")
    op.drop_column("lessons", "digest_week")

    op.drop_constraint("ck_ingest_items_origin_matches_source", "ingest_items", type_="check")
    op.drop_constraint("ck_ingest_items_feed_summary_length", "ingest_items", type_="check")
    op.drop_index("ix_ingest_items_source_id", table_name="ingest_items")
    op.drop_constraint("fk_ingest_items_source_id_sources", "ingest_items", type_="foreignkey")
    op.drop_column("ingest_items", "feed_summary")
    op.drop_column("ingest_items", "source_id")

    op.drop_table("sources")
    postgresql.ENUM(name="source_kind").drop(op.get_bind(), checkfirst=False)
