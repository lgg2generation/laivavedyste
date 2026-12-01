"""The device's local day as a UTC window (FR-01). Stdlib only.

`day_window(now, tz_name)` gives the local date of `now` in the IANA zone
`tz_name` and the UTC instants of that date's midnight and the next one, so a
day is 23, 24 or 25 hours long. Every way a zone name can fail becomes
`ValueError`, which the session route answers with 422 on `tz`.
"""

import re
import zoneinfo
from dataclasses import dataclass
from datetime import UTC, date, datetime, time, timedelta

MAX_TZ_NAME_LENGTH = 64

# IANA names: path segments of letters, digits, `_`, `+`, `-` (e.g. `Etc/GMT+2`,
# `America/Port-au-Prince`). Rejects absolute or relative paths, `:`, NUL and empty
# segments before any zone file is looked up.
_TZ_NAME_RE = re.compile(r"[A-Za-z0-9_+-]+(/[A-Za-z0-9_+-]+)*")


@dataclass(frozen=True)
class DayWindow:
    date: date
    start: datetime  # UTC, inclusive
    end: datetime  # UTC, exclusive


def _zone(tz_name: str) -> zoneinfo.ZoneInfo:
    if len(tz_name) > MAX_TZ_NAME_LENGTH:
        raise ValueError(f"time zone name longer than {MAX_TZ_NAME_LENGTH} characters")
    if not _TZ_NAME_RE.fullmatch(tz_name) or any(
        part in {".", ".."} for part in tz_name.split("/")
    ):
        raise ValueError("malformed time zone name")
    try:
        return zoneinfo.ZoneInfo(tz_name)
    except (zoneinfo.ZoneInfoNotFoundError, ValueError, OSError):
        # OSError: e.g. `Europe` names a directory (IsADirectoryError on some systems).
        raise ValueError("unknown time zone") from None


def day_window(now: datetime, tz_name: str) -> DayWindow:
    """Local day of `now` in `tz_name`. Raises ValueError for an unknown or malformed zone.

    A midnight skipped by a DST jump resolves with `fold=0` (zoneinfo's rule).
    """
    if now.tzinfo is None or now.utcoffset() is None:
        raise TypeError("now must be timezone-aware")
    zone = _zone(tz_name)
    local_date = now.astimezone(zone).date()
    start = datetime.combine(local_date, time(0), zone)
    end = datetime.combine(local_date + timedelta(days=1), time(0), zone)
    return DayWindow(date=local_date, start=start.astimezone(UTC), end=end.astimezone(UTC))
