"""`backend/sources.json`: the news sources, kept in the repository (stdlib only, FR-20).

`load_sources` validates the whole file and returns either every source or no
source and the errors, each as `<path>: <message>` (e.g. `sources[1].url: must be
https`). The worker syncs a valid file into the `sources` table (pipeline.sources).
"""

import json
import re
from dataclasses import dataclass
from pathlib import Path
from typing import Any
from urllib.parse import urlsplit

from learn_backend.content_rules import MAX_URL_LENGTH

KINDS = ("feed", "hn", "arxiv")
KEYWORD_KINDS = frozenset({"hn", "arxiv"})
DEFAULT_INTERVAL_HOURS = 6
MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS = 1, 168
MAX_SLUG = 64
MAX_KEYWORD = 100
MAX_KEYWORDS = 50
SLUG_RE = re.compile(r"[a-z0-9]+(-[a-z0-9]+)*")
FIELDS = frozenset({"slug", "kind", "url", "keywords", "topic_hint", "poll_interval_hours"})
DEFAULT_PATH = Path(__file__).resolve().parents[3] / "sources.json"


@dataclass(frozen=True)
class SourceSpec:
    slug: str
    kind: str
    url: str
    keywords: tuple[str, ...] = ()
    topic_hint: str | None = None
    poll_interval_hours: int = DEFAULT_INTERVAL_HOURS


def _url_error(url: object) -> str | None:
    if not isinstance(url, str) or not url:
        return "must be a non-empty string"
    if len(url) > MAX_URL_LENGTH:
        return f"must be at most {MAX_URL_LENGTH} characters"
    try:
        parts = urlsplit(url)
        parts.port  # noqa: B018 - raises ValueError for a bad port
    except ValueError:
        return "is not a valid URL"
    if parts.scheme != "https":
        return "must be https"
    if not parts.hostname or "@" in parts.netloc:
        return "must have a host and no user info"
    return None


def _source(index: int, raw: object, errors: list[str]) -> SourceSpec | None:
    path = f"sources[{index}]"
    if not isinstance(raw, dict):
        errors.append(f"{path}: must be an object")
        return None
    before = len(errors)
    for key in sorted(set(raw) - FIELDS):
        errors.append(f"{path}.{key}: unknown field")

    slug = raw.get("slug")
    if not isinstance(slug, str) or len(slug) > MAX_SLUG or not SLUG_RE.fullmatch(slug):
        errors.append(f"{path}.slug: must be a slug (lowercase letters, digits, hyphens)")
    kind = raw.get("kind")
    if kind not in KINDS:
        errors.append(f"{path}.kind: must be one of {', '.join(KINDS)}")
    url_error = _url_error(raw.get("url"))
    if url_error:
        errors.append(f"{path}.url: {url_error}")

    keywords: Any = raw.get("keywords", [])
    if (
        not isinstance(keywords, list)
        or len(keywords) > MAX_KEYWORDS
        or not all(isinstance(k, str) and k.strip() and len(k) <= MAX_KEYWORD for k in keywords)
    ):
        errors.append(
            f"{path}.keywords: must be a list of at most {MAX_KEYWORDS} non-empty strings"
        )
        keywords = []
    elif kind in KEYWORD_KINDS and not keywords:
        errors.append(f"{path}.keywords: required for kind {kind}")

    topic_hint = raw.get("topic_hint")
    if topic_hint is not None and (
        not isinstance(topic_hint, str) or not SLUG_RE.fullmatch(topic_hint)
    ):
        errors.append(f"{path}.topic_hint: must be a topic slug")

    interval = raw.get("poll_interval_hours", DEFAULT_INTERVAL_HOURS)
    if (
        not isinstance(interval, int)
        or isinstance(interval, bool)
        or not MIN_INTERVAL_HOURS <= interval <= MAX_INTERVAL_HOURS
    ):
        errors.append(
            f"{path}.poll_interval_hours: must be an integer "
            f"{MIN_INTERVAL_HOURS}-{MAX_INTERVAL_HOURS}"
        )

    if len(errors) > before:
        return None
    return SourceSpec(
        slug=str(slug),
        kind=str(kind),
        url=str(raw["url"]),
        keywords=tuple(k.strip() for k in keywords),
        topic_hint=topic_hint,
        poll_interval_hours=int(interval),
    )


def load_sources(path: Path | str = DEFAULT_PATH) -> tuple[list[SourceSpec], list[str]]:
    """(sources, []) for a valid file, else ([], errors)."""
    try:
        data = json.loads(Path(path).read_text(encoding="utf-8"))
    except OSError as exc:
        return [], [f"sources.json: cannot read ({type(exc).__name__})"]
    except (ValueError, UnicodeError):
        return [], ["sources.json: not valid JSON"]
    if not isinstance(data, dict):
        return [], ["sources.json: must be an object with a `sources` list"]
    errors = [f"{key}: unknown field" for key in sorted(set(data) - {"sources"})]
    raw_sources = data.get("sources")
    if not isinstance(raw_sources, list):
        return [], [*errors, "sources: must be a list"]

    specs: list[SourceSpec] = []
    seen: set[str] = set()
    for index, raw in enumerate(raw_sources):
        spec = _source(index, raw, errors)
        if spec is None:
            continue
        if spec.slug in seen:
            errors.append(f"sources[{index}].slug: duplicate slug {spec.slug!r}")
            continue
        seen.add(spec.slug)
        specs.append(spec)
    if errors:
        return [], errors
    return specs, []
