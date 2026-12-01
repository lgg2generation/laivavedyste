"""Weekly digest of skipped items, written to the inbox (FR-21, design §5).

On the first run of an ISO week (Europe/Vilnius), the previous week's items that
were skipped for their score become one `text` lesson in topic `news`, titled
`Skipped in <YYYY-Www>`, status `inbox`, no cards, no model call. The unique
`lessons.digest_week` keeps it to one per week.

The body is our own Markdown built from stored fields. Titles and reasons came
from feeds and the model, so Markdown control characters in them are escaped and
whitespace collapsed (one line per entry); link URLs (canonical http(s) URLs)
have parentheses, spaces and angle brackets percent-encoded so they cannot end
the link early.

`digest_markdown` and the week helpers are stdlib only (unit-tested locally);
`maybe_write_digest` loads SQLAlchemy when called.
"""

import logging
import re
from collections.abc import Sequence
from dataclasses import dataclass
from datetime import datetime, timedelta
from typing import TYPE_CHECKING
from zoneinfo import ZoneInfo

from learn_backend.pipeline.extract import WHITESPACE_RE

if TYPE_CHECKING:
    from sqlalchemy.orm import Session

    from learn_backend.models import Lesson

log = logging.getLogger("learn_backend.pipeline.digest")

ZONE = ZoneInfo("Europe/Vilnius")
MAX_ENTRIES = 100
_MARKDOWN_SPECIAL_RE = re.compile(r"([\\`*_\[\]()<>!#|~])")
# GFM turns bare `http://…`, `https://…` and `www.…` into links: break them.
_SCHEME_SEPARATOR_RE = re.compile(r":(?=//)")
_WWW_DOT_RE = re.compile(r"(?i)(?<![a-z0-9])(www)\.")
_URL_ESCAPES = {"(": "%28", ")": "%29", " ": "%20", "<": "%3C", ">": "%3E", "\\": "%5C"}


@dataclass(frozen=True)
class DigestItem:
    title: str | None
    url: str
    relevance: int
    reason: str | None


def escape_markdown(text: str) -> str:
    """One line of literal text: whitespace collapsed, control characters escaped, and
    bare URLs broken so the renderer cannot autolink them."""
    escaped = _MARKDOWN_SPECIAL_RE.sub(r"\\\1", WHITESPACE_RE.sub(" ", text).strip())
    escaped = _SCHEME_SEPARATOR_RE.sub(r"\\:", escaped)
    return _WWW_DOT_RE.sub(r"\1\\.", escaped)


def encode_link(url: str) -> str:
    """A URL safe inside `(...)`: parentheses, whitespace and angle brackets encoded."""
    encoded = "".join(_URL_ESCAPES.get(char, char) for char in url)
    return WHITESPACE_RE.sub("%20", encoded)


def digest_title(week: str) -> str:
    return f"Skipped in {week}"


def week_label(moment: datetime) -> str:
    year, week, _ = moment.astimezone(ZONE).isocalendar()
    return f"{year}-W{week:02d}"


def previous_week(now: datetime) -> tuple[str, datetime, datetime]:
    """(label, start, end) of the ISO week before `now`'s, in Vilnius time; start and
    end are aware datetimes (UTC), end exclusive."""
    local = now.astimezone(ZONE)
    monday = (local - timedelta(days=local.weekday())).date()
    this_week = datetime(monday.year, monday.month, monday.day, tzinfo=ZONE)
    last_monday = monday - timedelta(days=7)
    start = datetime(last_monday.year, last_monday.month, last_monday.day, tzinfo=ZONE)
    utc = ZoneInfo("UTC")
    return week_label(start), start.astimezone(utc), this_week.astimezone(utc)


def digest_markdown(items: Sequence[DigestItem], week: str) -> str:
    """The digest body: an intro line and one list entry per item (at most 100)."""
    lines = [
        f"Items the news pipeline skipped in {week}, highest score first.",
        "",
    ]
    for item in items[:MAX_ENTRIES]:
        text = escape_markdown(item.title or item.url) or escape_markdown(item.url)
        reason = escape_markdown(item.reason or "")
        lines.append(f"- [{text}]({encode_link(item.url)}) — {item.relevance}/10: {reason}")
    return "\n".join(lines) + "\n"


def maybe_write_digest(session: "Session", now: datetime) -> "Lesson | None":
    """Write last week's digest unless it exists or nothing was skipped for its score.
    Returns the new lesson, else None."""
    from sqlalchemy import func, select
    from sqlalchemy.exc import IntegrityError

    from learn_backend.models import (
        IngestItem,
        IngestStatus,
        Lesson,
        LessonStatus,
        LessonType,
    )
    from learn_backend.pipeline.topics import news_topic

    week, start, end = previous_week(now)
    exists = session.scalar(select(Lesson.id).where(Lesson.digest_week == week))
    if exists is not None:
        session.commit()
        return None
    rows = session.execute(
        select(IngestItem.title, IngestItem.canonical_url, IngestItem.relevance, IngestItem.reason)
        .where(
            IngestItem.status == IngestStatus.skipped,
            # Duplicates and "already a lesson" are skipped before scoring: no relevance.
            IngestItem.relevance.is_not(None),
            IngestItem.processed_at >= start,
            IngestItem.processed_at < end,
        )
        .order_by(IngestItem.relevance.desc(), IngestItem.processed_at, IngestItem.id)
        .limit(MAX_ENTRIES)
    ).all()
    if not rows:
        session.commit()
        return None
    items = [
        DigestItem(title, url, int(relevance), reason) for title, url, relevance, reason in rows
    ]
    topic = news_topic(session)
    highest = session.scalar(
        select(func.coalesce(func.max(Lesson.position), -1)).where(Lesson.topic_id == topic.id)
    )
    lesson = Lesson(
        topic_id=topic.id,
        type=LessonType.text,
        title=digest_title(week),
        body_md=digest_markdown(items, week),
        status=LessonStatus.inbox,
        position=int(highest) + 1,
        digest_week=week,
    )
    session.add(lesson)
    try:
        session.commit()
    except IntegrityError:
        session.rollback()
        log.info("digest for %s already written", week)
        return None
    log.info("digest for %s written with %d items", week, len(items))
    return lesson
