"""FSRS scheduling: card learning step, review flags [FR-02, FR-04]

Revision ID: 0003
Revises: 0001
Create Date: 2026-12-01

`down_revision` is "0001" while add-seed-content (#4, revision 0002) is built
in parallel; it is re-pointed to "0002" when this change lands after #4.
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0003"
down_revision: str | None = "0001"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column("cards", sa.Column("step", sa.Integer(), nullable=True))
    op.create_check_constraint("ck_cards_step_nonnegative", "cards", "step IS NULL OR step >= 0")
    op.create_check_constraint(
        "ck_cards_step_matches_state",
        "cards",
        "(state IN ('learning', 'relearning')) = (step IS NOT NULL)",
    )
    op.add_column(
        "reviews",
        sa.Column("too_fast", sa.Boolean(), server_default=sa.text("false"), nullable=False),
    )
    op.add_column(
        "reviews",
        sa.Column("applied", sa.Boolean(), server_default=sa.text("true"), nullable=False),
    )


def downgrade() -> None:
    op.drop_column("reviews", "applied")
    op.drop_column("reviews", "too_fast")
    op.drop_constraint("ck_cards_step_matches_state", "cards", type_="check")
    op.drop_constraint("ck_cards_step_nonnegative", "cards", type_="check")
    op.drop_column("cards", "step")
