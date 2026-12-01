"""FR-01: the local day window of the device's time zone (`learn_backend.days.day_window`).

Cases that need real zone data skip when the sandbox has no tzdata; CI always has it.
Malformed names are rejected before any zone data is read, so those cases always run.
"""

import zoneinfo
from datetime import UTC, date, datetime, timedelta

import pytest

from learn_backend.days import MAX_TZ_NAME_LENGTH, DayWindow, day_window


def _has_tzdata() -> bool:
    try:
        zoneinfo.ZoneInfo("Europe/Vilnius")
    except zoneinfo.ZoneInfoNotFoundError:
        return False
    return True


needs_tzdata = pytest.mark.skipif(
    not _has_tzdata(), reason="no tz database in this environment (CI has one)"
)


@needs_tzdata
def test_fr01_due_reviews_up_to_the_end_of_the_local_day() -> None:
    window = day_window(datetime(2026, 12, 1, 8, 0, tzinfo=UTC), "Europe/Vilnius")

    assert window == DayWindow(
        date=date(2026, 12, 1),
        start=datetime(2026, 11, 30, 22, 0, tzinfo=UTC),
        end=datetime(2026, 12, 1, 22, 0, tzinfo=UTC),
    )
    assert window.start.tzinfo is UTC
    assert window.end.tzinfo is UTC


@needs_tzdata
def test_fr01_day_boundary_follows_the_device_time_zone() -> None:
    now = datetime(2026, 12, 1, 22, 30, tzinfo=UTC)

    vilnius = day_window(now, "Europe/Vilnius")
    utc = day_window(now, "UTC")

    assert vilnius.date == date(2026, 12, 2)
    assert vilnius.start == datetime(2026, 12, 1, 22, 0, tzinfo=UTC)
    assert vilnius.end == datetime(2026, 12, 2, 22, 0, tzinfo=UTC)
    assert utc == DayWindow(
        date=date(2026, 12, 1),
        start=datetime(2026, 12, 1, 0, 0, tzinfo=UTC),
        end=datetime(2026, 12, 2, 0, 0, tzinfo=UTC),
    )


@needs_tzdata
def test_fr01_daylight_saving_day_has_25_hours() -> None:
    window = day_window(datetime(2026, 10, 25, 12, 0, tzinfo=UTC), "Europe/Vilnius")

    assert window.start == datetime(2026, 10, 24, 21, 0, tzinfo=UTC)
    assert window.end == datetime(2026, 10, 25, 22, 0, tzinfo=UTC)
    assert window.end - window.start == timedelta(hours=25)


@needs_tzdata
def test_fr01_spring_forward_day_has_23_hours() -> None:
    window = day_window(datetime(2026, 3, 29, 12, 0, tzinfo=UTC), "Europe/Vilnius")

    assert window.start == datetime(2026, 3, 28, 22, 0, tzinfo=UTC)
    assert window.end == datetime(2026, 3, 29, 21, 0, tzinfo=UTC)


@needs_tzdata
def test_fr01_now_in_another_offset_is_the_same_instant() -> None:
    eastern = datetime(2026, 12, 1, 17, 30, tzinfo=zoneinfo.ZoneInfo("America/New_York"))

    assert day_window(eastern, "Europe/Vilnius").date == date(2026, 12, 2)


@needs_tzdata
@pytest.mark.parametrize("name", ["Mars/Base", "Europe"])
def test_fr01_unknown_zone_is_rejected(name: str) -> None:
    with pytest.raises(ValueError):
        day_window(datetime(2026, 12, 1, 8, 0, tzinfo=UTC), name)


@pytest.mark.parametrize(
    "name",
    [
        "+02:00",
        "../../etc/passwd",
        "/etc/localtime",
        "Europe/../UTC",
        "",
        "Europe/Vilnius\x00",
        "A" * (MAX_TZ_NAME_LENGTH + 1),
    ],
)
def test_fr01_malformed_zone_is_rejected(name: str) -> None:
    assert MAX_TZ_NAME_LENGTH == 64
    with pytest.raises(ValueError):
        day_window(datetime(2026, 12, 1, 8, 0, tzinfo=UTC), name)


def test_fr01_naive_now_is_a_programming_error() -> None:
    with pytest.raises(TypeError):
        day_window(datetime(2026, 12, 1, 8, 0), "UTC")
