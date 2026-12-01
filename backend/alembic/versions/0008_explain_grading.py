"""Explain-it-back grades [FR-24]

Revision ID: 0008
Revises: 0007
Create Date: 2026-12-01

Adds `grades` (one row per graded answer, keyed by the answer's client-generated
review id, no foreign key to `reviews` because the grade is normally written
first), lets `llm_calls.purpose` be `grade`, and drops the never-written
`reviews.llm_grade` column.

Downgrade drops `grades` and the `grade` call rows (the old purpose check would
reject them), and re-adds `reviews.llm_grade` as an empty nullable jsonb column.
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "0008"
down_revision: str | None = "0007"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

# A result exactly when done; any other status holds none of it.
DONE_HAS_RESULT = (
    "CASE WHEN status = 'done' "
    "THEN score IS NOT NULL AND missing_points IS NOT NULL AND feedback IS NOT NULL "
    "ELSE score IS NULL AND missing_points IS NULL AND feedback IS NULL END"
)


def upgrade() -> None:
    op.create_table(
        "grades",
        sa.Column("review_id", postgresql.UUID(as_uuid=True), nullable=False),
        sa.Column("card_id", postgresql.UUID(as_uuid=True), nullable=False),
        sa.Column("answer_text", sa.Text(), nullable=False),
        sa.Column("source", sa.Text(), nullable=False),
        sa.Column(
            "answer_mode",
            postgresql.ENUM(name="answer_mode", create_type=False),
            nullable=False,
        ),
        sa.Column("status", sa.Text(), server_default=sa.text("'pending'"), nullable=False),
        sa.Column("score", sa.SmallInteger(), nullable=True),
        sa.Column("missing_points", postgresql.JSONB(), nullable=True),
        sa.Column("feedback", sa.Text(), nullable=True),
        sa.Column("error", sa.Text(), nullable=True),
        sa.Column("attempts", sa.Integer(), server_default=sa.text("0"), nullable=False),
        sa.Column("claimed_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("graded_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), nullable=False
        ),
        sa.PrimaryKeyConstraint("review_id", name="pk_grades"),
        sa.ForeignKeyConstraint(
            ["card_id"], ["cards.id"], name="fk_grades_card_id_cards", ondelete="CASCADE"
        ),
        sa.CheckConstraint(
            "char_length(answer_text) BETWEEN 1 AND 4000", name="ck_grades_answer_text_length"
        ),
        sa.CheckConstraint("source IN ('live', 'late')", name="ck_grades_source_known"),
        sa.CheckConstraint(
            "answer_mode IN ('typed', 'spoken')", name="ck_grades_answer_mode_known"
        ),
        sa.CheckConstraint(
            "status IN ('pending', 'grading', 'done', 'failed')", name="ck_grades_status_known"
        ),
        sa.CheckConstraint("score BETWEEN 0 AND 3", name="ck_grades_score_range"),
        sa.CheckConstraint(
            "error IN ('invalid_output', 'provider_error', 'budget')",
            name="ck_grades_error_known",
        ),
        sa.CheckConstraint("attempts >= 0", name="ck_grades_attempts_nonnegative"),
        sa.CheckConstraint(DONE_HAS_RESULT, name="ck_grades_done_has_result"),
        sa.CheckConstraint(
            "(status = 'failed') = (error IS NOT NULL)", name="ck_grades_failed_has_error"
        ),
    )
    # Serves the grader's claim order and the API's live-queue count (status, source).
    op.create_index(
        "ix_grades_status_source_created_at_review_id",
        "grades",
        ["status", "source", "created_at", "review_id"],
    )
    op.create_index("ix_grades_card_id", "grades", ["card_id"])

    op.drop_constraint("ck_llm_calls_purpose_known", "llm_calls", type_="check")
    op.create_check_constraint(
        "ck_llm_calls_purpose_known",
        "llm_calls",
        "purpose IN ('score', 'draft', 'repair', 'grade')",
    )

    op.drop_column("reviews", "llm_grade")


def downgrade() -> None:
    op.add_column("reviews", sa.Column("llm_grade", postgresql.JSONB(), nullable=True))

    op.execute("DELETE FROM llm_calls WHERE purpose = 'grade'")
    op.drop_constraint("ck_llm_calls_purpose_known", "llm_calls", type_="check")
    op.create_check_constraint(
        "ck_llm_calls_purpose_known", "llm_calls", "purpose IN ('score', 'draft', 'repair')"
    )

    op.drop_index("ix_grades_card_id", table_name="grades")
    op.drop_index("ix_grades_status_source_created_at_review_id", table_name="grades")
    op.drop_table("grades")
