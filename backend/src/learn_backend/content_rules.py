"""Per-type content rules (stdlib only, FR-03, FR-04, FR-23).

Each function takes the merged state of a lesson or card (POST body, or the
stored row with a PATCH applied) and returns `(field, message)` pairs; an
empty list means the row is valid. Routers turn the pairs into a 422.
"""

import re
from collections.abc import Mapping
from typing import Any
from urllib.parse import parse_qs, urlsplit

Errors = list[tuple[str, str]]

LESSON_TYPES = frozenset({"text", "image", "youtube", "link"})
SUPPORTED_CARD_TYPES = frozenset({"recall", "multiple_choice", "explain_back"})
# Length limits shared by the API schemas and the seed validator (FR-17).
MAX_URL_LENGTH = 2048
MAX_TITLE = 200
MAX_BODY_MD = 200_000
MAX_CARD_TEXT = 20_000
MAX_OPTION = 500
MIN_OPTIONS, MAX_OPTIONS = 2, 6

_YOUTUBE_ID_RE = re.compile(r"^[A-Za-z0-9_-]{11}$")
_YOUTUBE_WATCH_HOSTS = frozenset({"youtube.com", "www.youtube.com", "m.youtube.com"})


def _blank(value: object) -> bool:
    return value is None or (isinstance(value, str) and not value.strip())


def is_http_url(value: object) -> bool:
    if not isinstance(value, str) or len(value) > MAX_URL_LENGTH:
        return False
    try:
        parts = urlsplit(value)
    except ValueError:
        return False
    return parts.scheme in ("http", "https") and bool(parts.hostname)


def is_youtube_url(value: object) -> bool:
    """https youtube.com / www. / m. `/watch?v=<id>`, or `youtu.be/<id>`."""
    if not isinstance(value, str) or len(value) > MAX_URL_LENGTH:
        return False
    try:
        parts = urlsplit(value)
        port = parts.port
    except ValueError:
        return False
    if parts.scheme != "https" or parts.username or parts.password or port is not None:
        return False
    host = parts.hostname or ""
    if host in _YOUTUBE_WATCH_HOSTS and parts.path == "/watch":
        ids = parse_qs(parts.query).get("v", [])
        return len(ids) == 1 and bool(_YOUTUBE_ID_RE.match(ids[0]))
    if host == "youtu.be":
        return bool(_YOUTUBE_ID_RE.match(parts.path.removeprefix("/")))
    return False


def lesson_errors(fields: Mapping[str, Any]) -> Errors:
    lesson_type = fields.get("type")
    if lesson_type not in LESSON_TYPES:
        return [("type", "must be one of text, image, youtube, link")]

    errors: Errors = []
    media_url = fields.get("media_url")
    source_url = fields.get("source_url")
    start, end = fields.get("video_start_s"), fields.get("video_end_s")

    if lesson_type == "text" and _blank(fields.get("body_md")):
        errors.append(("body_md", "is required for a text lesson"))

    if lesson_type == "youtube":
        if not is_youtube_url(media_url):
            errors.append(("media_url", "must be a YouTube watch or youtu.be URL"))
        if start is not None and start < 0:
            errors.append(("video_start_s", "must be 0 or more"))
        if end is not None and end <= (start if start is not None and start >= 0 else 0):
            errors.append(("video_end_s", "must be after video_start_s"))
    else:
        if media_url is not None and not is_http_url(media_url):
            errors.append(("media_url", "must be an http(s) URL"))
        elif lesson_type == "image" and media_url is None:
            errors.append(("media_url", "is required for an image lesson"))
        for name, value in (("video_start_s", start), ("video_end_s", end)):
            if value is not None:
                errors.append((name, "is only allowed on a youtube lesson"))

    if source_url is not None and not is_http_url(source_url):
        errors.append(("source_url", "must be an http(s) URL"))
    elif lesson_type == "link" and source_url is None:
        errors.append(("source_url", "is required for a link lesson"))

    return errors


def _options_errors(options: object) -> Errors:
    if not isinstance(options, list):
        return [("options", f"must be a list of {MIN_OPTIONS}-{MAX_OPTIONS} strings")]
    if not MIN_OPTIONS <= len(options) <= MAX_OPTIONS:
        return [("options", f"must hold {MIN_OPTIONS}-{MAX_OPTIONS} options")]
    if any(_blank(option) or not isinstance(option, str) for option in options):
        return [("options", "must be non-empty strings")]
    if len({option.strip() for option in options}) != len(options):
        return [("options", "must be distinct")]
    return []


def card_errors(fields: Mapping[str, Any]) -> Errors:
    card_type = fields.get("type")
    if card_type not in SUPPORTED_CARD_TYPES:
        return [
            ("type", "must be recall, multiple_choice or explain_back (other types come later)")
        ]

    errors: Errors = []
    answer, options = fields.get("answer"), fields.get("options")
    if _blank(fields.get("prompt")):
        errors.append(("prompt", "is required"))
    if _blank(answer):
        errors.append(("answer", "is required"))

    if card_type in ("recall", "explain_back"):
        # An explain-back answer holds the key points an explanation must cover (FR-23).
        if options is not None:
            errors.append(("options", f"must be null for a {card_type} card"))
    else:
        option_errors = _options_errors(options)
        errors.extend(option_errors)
        if (
            not option_errors
            and isinstance(answer, str)
            and not _blank(answer)
            and answer.strip() not in {str(option).strip() for option in options}
        ):
            errors.append(("answer", "must be one of the options"))

    return errors
