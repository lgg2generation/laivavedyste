"""FR-02: the server's "now" is an aware UTC datetime."""

from datetime import UTC, datetime, timedelta

from learn_backend.clock import get_now


def test_fr02_get_now_is_aware_utc() -> None:
    now = get_now()

    assert now.tzinfo is UTC
    assert abs(now - datetime.now(UTC)) < timedelta(seconds=5)
