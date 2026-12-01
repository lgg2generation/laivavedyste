"""Lesson position and seed keys [FR-03, FR-17]

Revision ID: 0002
Revises: 0001
Create Date: 2026-12-01
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0002"
down_revision: str | None = "0001"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column(
        "lessons",
        sa.Column("position", sa.Integer(), server_default=sa.text("0"), nullable=False),
    )
    op.create_check_constraint("ck_lessons_position_nonnegative", "lessons", "position >= 0")
    op.add_column("lessons", sa.Column("seed_key", sa.Text(), nullable=True))
    op.create_unique_constraint("uq_lessons_seed_key", "lessons", ["seed_key"])
    op.add_column("cards", sa.Column("seed_key", sa.Text(), nullable=True))
    op.create_unique_constraint("uq_cards_seed_key", "cards", ["seed_key"])


def downgrade() -> None:
    op.drop_constraint("uq_cards_seed_key", "cards", type_="unique")
    op.drop_column("cards", "seed_key")
    op.drop_constraint("uq_lessons_seed_key", "lessons", type_="unique")
    op.drop_column("lessons", "seed_key")
    op.drop_constraint("ck_lessons_position_nonnegative", "lessons", type_="check")
    op.drop_column("lessons", "position")
