"""Index reviews (created_at, id) for GET /reviews?since= [FR-19]

Revision ID: 0005
Revises: 0003
Create Date: 2026-12-01

The app's sync pages through reviews by `created_at` (change add-app-sync).
`down_revision` is re-pointed at the real head when this change lands after
the news pipeline's revision.
"""

from collections.abc import Sequence

from alembic import op

revision: str = "0005"
down_revision: str | None = "0003"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_index("ix_reviews_created_at", "reviews", ["created_at", "id"])


def downgrade() -> None:
    op.drop_index("ix_reviews_created_at", table_name="reviews")
