"""The server's "now" as a FastAPI dependency, so tests can set the time (FR-02)."""

from datetime import UTC, datetime


def get_now() -> datetime:
    """Current time, timezone-aware UTC. Override with `app.dependency_overrides[get_now]`."""
    return datetime.now(UTC)
