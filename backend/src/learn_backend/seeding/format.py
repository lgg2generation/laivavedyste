"""Seed file format: parse and validate a seed folder (stdlib only, FR-17).

A seed folder holds `seed.json` (set name and topics) and one Markdown file
per lesson, `NN-<key>.md`: front matter, the lesson body, then a line-based
card block after `<!-- cards -->`. `load_seed` reports every problem it finds
with its file and line; the format is described in the add-seed-content design.
"""

import json
import os
import re
from collections.abc import Iterable, Iterator
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from learn_backend.content_rules import (
    MAX_BODY_MD,
    MAX_CARD_TEXT,
    MAX_OPTION,
    MAX_TITLE,
    MAX_URL_LENGTH,
    card_errors,
    lesson_errors,
)

MANIFEST = "seed.json"
CARDS_MARKER = "<!-- cards -->"
SLUG_RE = re.compile(r"^[a-z0-9]+(-[a-z0-9]+)*$")
LESSON_FILE_RE = re.compile(r"^(\d{2})-([a-z0-9]+(?:-[a-z0-9]+)*)\.md$")
CARD_HEADER_RE = re.compile(r"^### (\S+)(?: (\S+))?\s*$")
OPTION_RE = re.compile(r"^- \[([ x])\] (.*)$")
FENCE_RE = re.compile(r"^\s{0,3}(`{3,}|~{3,})")
LINK_RE = re.compile(r"\]\(\s*<?([^)\s>]+)")
AUTOLINK_RE = re.compile(r"<([a-zA-Z][a-zA-Z0-9+.-]*://[^>\s]+)>")
REFERENCE_LINK_RE = re.compile(r"^\s{0,3}\[[^\]]+\]:\s*<?([^\s>]+)")
BARE_URL_RE = re.compile(r"(?<![<(\w])([a-zA-Z][a-zA-Z0-9+.-]*://[^\s)>\]]*[^\s)>\].,;:!?])")
INLINE_CODE_RE = re.compile(r"(`+)(?:(?!\1).)+?\1")

TOPIC_KINDS = ("phase", "tag")
MAX_SLUG = 80
MAX_TOPIC_NAME = 120
INT32_MAX = 2**31 - 1

# Seed rules, stricter than the API.
MIN_CARDS, MAX_CARDS = 3, 8
MAX_RECALL_ANSWER = 60
# An explain-back answer lists the key points an explanation must cover (FR-23).
MAX_EXPLAIN_ANSWER = 400
MAX_EXPLAIN_CARDS = 1
MIN_SEED_OPTIONS, MAX_SEED_OPTIONS = 3, 5
MAX_SEED_OPTION = 120
MIN_WORDS, MAX_WORDS = 300, 1100

CARD_KINDS = {"recall": "recall", "mcq": "multiple_choice", "explain": "explain_back"}
HEADER_HELP = "'### recall <key>', '### mcq <key>' or '### explain <key>'"
FRONT_MATTER_NAMES = ("key", "topic", "title", "source", "type", "media", "start", "end")
REQUIRED_FRONT_MATTER = ("key", "topic", "title", "source")


@dataclass(frozen=True)
class SeedError:
    path: str
    line: int
    message: str

    def __str__(self) -> str:
        return f"{self.path}:{self.line}: {self.message}"


@dataclass(frozen=True)
class SeedTopic:
    slug: str
    name: str
    kind: str
    position: int


@dataclass(frozen=True)
class SeedCard:
    key: str
    seed_key: str
    type: str  # "recall" | "multiple_choice" | "explain_back"
    prompt: str
    answer: str
    options: list[str] | None
    explanation: str | None
    line: int


@dataclass(frozen=True)
class SeedLesson:
    key: str
    seed_key: str
    position: int
    topic: str
    type: str
    title: str
    body_md: str | None
    source_url: str | None
    media_url: str | None
    video_start_s: int | None
    video_end_s: int | None
    cards: list[SeedCard]
    path: str


@dataclass(frozen=True)
class SeedSet:
    name: str
    topics: list[SeedTopic]
    lessons: list[SeedLesson]
    path: str

    @property
    def cards(self) -> list[SeedCard]:
        return [card for lesson in self.lessons for card in lesson.cards]


@dataclass
class _Lines:
    """Errors for one file; `add` keeps the order they were found in."""

    path: str
    errors: list[SeedError] = field(default_factory=list)

    def add(self, line: int, message: str) -> None:
        self.errors.append(SeedError(self.path, line, message))


def _rel(directory: str, name: str) -> str:
    return os.path.join(directory, name)


def load_seed(path: str | os.PathLike[str]) -> tuple[SeedSet | None, list[SeedError]]:
    """Parse and validate the seed folder at `path`; the set is None if anything is wrong."""
    directory = os.fspath(path)
    root = Path(directory)
    if not root.is_dir():
        return None, [SeedError(directory, 0, "seed directory does not exist")]

    errors: list[SeedError] = []
    manifest_path = _rel(directory, MANIFEST)
    manifest = _load_manifest(root / MANIFEST, manifest_path, errors)

    lessons: list[SeedLesson] = []
    numbers: dict[str, str] = {}
    keys: dict[str, str] = {}
    for entry in sorted(root.iterdir(), key=lambda p: p.name):
        if entry.name == MANIFEST:
            continue
        rel = _rel(directory, entry.name)
        match = LESSON_FILE_RE.match(entry.name)
        if not entry.is_file() or match is None:
            errors.append(SeedError(rel, 0, "unexpected file: expected seed.json or NN-<key>.md"))
            continue
        number, key = match.groups()
        if number in numbers:
            errors.append(
                SeedError(rel, 0, f"lesson number {number} already used by {numbers[number]}")
            )
        numbers.setdefault(number, rel)
        if key in keys:
            errors.append(SeedError(rel, 0, f"lesson key {key!r} already used by {keys[key]}"))
        keys.setdefault(key, rel)
        set_name = manifest[0] if manifest else "set"
        topics = {topic.slug for topic in manifest[1]} if manifest else None
        lesson = _parse_lesson(entry, rel, int(number), key, set_name, topics, errors)
        if lesson is not None:
            lessons.append(lesson)

    _check_unique_prompts(lessons, errors)

    if errors or manifest is None:
        return None, errors
    set_name, topics = manifest
    return SeedSet(name=set_name, topics=topics, lessons=lessons, path=directory), []


def _read_utf8(file: Path, out: _Lines) -> str | None:
    try:
        return file.read_text(encoding="utf-8")
    except UnicodeDecodeError:
        out.add(0, "not valid UTF-8")
        return None


# Manifest


def _load_manifest(
    file: Path, rel: str, errors: list[SeedError]
) -> tuple[str, list[SeedTopic]] | None:
    out = _Lines(rel)
    if not file.is_file():
        out.add(0, "missing seed.json (the set manifest)")
        errors.extend(out.errors)
        return None
    text = _read_utf8(file, out)
    if text is None:
        errors.extend(out.errors)
        return None
    try:
        data = json.loads(text)
    except json.JSONDecodeError as exc:
        out.add(exc.lineno, f"invalid JSON: {exc.msg}")
        errors.extend(out.errors)
        return None

    if not isinstance(data, dict):
        out.add(1, "must be a JSON object with 'set' and 'topics'")
        errors.extend(out.errors)
        return None
    for name in sorted(set(data) - {"set", "topics"}):
        out.add(_line_of(text, f'"{name}"'), f"unknown field {name!r}")
    set_name = data.get("set")
    if not isinstance(set_name, str) or not SLUG_RE.match(set_name):
        out.add(_line_of(text, '"set"'), "set must be a slug (lowercase words joined by '-')")
    raw_topics = data.get("topics")
    topics: list[SeedTopic] = []
    if not isinstance(raw_topics, list) or not raw_topics:
        out.add(_line_of(text, '"topics"'), "topics must be a non-empty list")
    else:
        seen: set[str] = set()
        for raw in raw_topics:
            topic = _topic(raw, text, out)
            if topic is None:
                continue
            if topic.slug in seen:
                out.add(_line_of(text, f'"{topic.slug}"'), f"topic slug {topic.slug!r} repeated")
            seen.add(topic.slug)
            topics.append(topic)
    errors.extend(out.errors)
    if out.errors or not isinstance(set_name, str):
        return None
    return set_name, topics


def _line_of(text: str, needle: str) -> int:
    for number, line in enumerate(text.splitlines(), start=1):
        if needle in line:
            return number
    return 1


def _topic(raw: object, text: str, out: _Lines) -> SeedTopic | None:
    if not isinstance(raw, dict):
        out.add(_line_of(text, '"topics"'), "each topic must be an object")
        return None
    slug, name, kind = raw.get("slug"), raw.get("name"), raw.get("kind")
    position = raw.get("position", 0)
    line = _line_of(text, f'"{slug}"') if isinstance(slug, str) else _line_of(text, '"topics"')
    before = len(out.errors)
    for unknown in sorted(set(raw) - {"slug", "name", "kind", "position"}):
        out.add(line, f"topic: unknown field {unknown!r}")
    if not isinstance(slug, str) or not SLUG_RE.match(slug) or len(slug) > MAX_SLUG:
        out.add(line, f"topic slug must be a slug of at most {MAX_SLUG} characters")
    if not isinstance(name, str) or not 1 <= len(name) <= MAX_TOPIC_NAME:
        out.add(line, f"topic name must be 1-{MAX_TOPIC_NAME} characters")
    if kind not in TOPIC_KINDS:
        out.add(line, "topic kind must be phase or tag")
    if (
        not isinstance(position, int)
        or isinstance(position, bool)
        or not 0 <= position <= INT32_MAX
    ):
        out.add(line, "topic position must be an integer of 0 or more")
    if len(out.errors) != before:
        return None
    return SeedTopic(slug=str(slug), name=str(name), kind=str(kind), position=int(position))


# Lesson files


def _parse_lesson(
    file: Path,
    rel: str,
    number: int,
    file_key: str,
    set_name: str,
    topics: set[str] | None,
    errors: list[SeedError],
) -> SeedLesson | None:
    out = _Lines(rel)
    text = _read_utf8(file, out)
    if text is None:
        errors.extend(out.errors)
        return None
    lines = text.splitlines()

    meta, meta_lines, body_start = _front_matter(lines, out)
    if meta is None:
        errors.extend(out.errors)
        return None

    body_lines, marker_line = _split_body(lines, body_start)
    body = "\n".join(body_lines).strip("\n")
    body_line = body_start + 1
    cards, card_count = _parse_cards(lines, marker_line, set_name, file_key, out)

    key = meta.get("key", "")
    if "key" in meta and key != file_key:
        out.add(meta_lines["key"], f"key must equal the file-name key {file_key!r}")
    if "topic" in meta and topics is not None and meta["topic"] not in topics:
        out.add(meta_lines["topic"], f"topic {meta['topic']!r} is not in seed.json")
    title = meta.get("title", "")
    if "title" in meta and not 1 <= len(title) <= MAX_TITLE:
        out.add(meta_lines["title"], f"title must be 1-{MAX_TITLE} characters")

    lesson_type = meta.get("type", "text")
    video = {}
    for name, column in (("start", "video_start_s"), ("end", "video_end_s")):
        if name in meta:
            if re.fullmatch(r"-?\d{1,9}", meta[name]):
                video[column] = int(meta[name])
            else:
                out.add(meta_lines[name], f"{column} must be a whole number of seconds")
    fields: dict[str, Any] = {
        "type": lesson_type,
        "body_md": body or None,
        "media_url": meta.get("media"),
        "source_url": meta.get("source"),
        "video_start_s": video.get("video_start_s"),
        "video_end_s": video.get("video_end_s"),
    }
    field_lines = {
        "type": meta_lines.get("type", 1),
        "body_md": body_line,
        "media_url": meta_lines.get("media", 1),
        "source_url": meta_lines.get("source", 1),
        "video_start_s": meta_lines.get("start", 1),
        "video_end_s": meta_lines.get("end", 1),
    }
    api_errors = lesson_errors(fields)
    for name, message in api_errors:
        out.add(field_lines.get(name, 1), f"{name} {message}")
    if len(body) > MAX_BODY_MD:
        out.add(body_line, f"body_md must be at most {MAX_BODY_MD} characters")
    for name in ("media_url", "source_url"):
        value = fields[name]
        if value is not None and len(value) > MAX_URL_LENGTH:
            out.add(field_lines[name], f"{name} must be at most {MAX_URL_LENGTH} characters")

    # Seed rules.
    source = meta.get("source")
    source_rejected = any(name == "source_url" for name, _ in api_errors)
    if source is not None and not source_rejected and not source.startswith("https://"):
        out.add(meta_lines["source"], "source must be an https:// URL")
    for line_no, url in _body_links(body_lines, body_start):
        if not url.startswith("https://"):
            out.add(line_no, f"link {url!r} must be https://")
    if lesson_type == "text" and body:
        words = prose_word_count(body)
        if not MIN_WORDS <= words <= MAX_WORDS:
            out.add(
                body_line,
                f"body_md has {words} words of prose; a text lesson needs {MIN_WORDS}-{MAX_WORDS}",
            )
    if not MIN_CARDS <= card_count <= MAX_CARDS:
        out.add(
            marker_line or 1, f"lesson has {card_count} cards; it needs {MIN_CARDS}-{MAX_CARDS}"
        )

    errors.extend(sorted(out.errors, key=lambda error: error.line))
    if out.errors:
        return None
    return SeedLesson(
        key=key,
        seed_key=f"{set_name}/{key}",
        position=number,
        topic=meta["topic"],
        type=lesson_type,
        title=title,
        body_md=body or None,
        source_url=fields["source_url"],
        media_url=fields["media_url"],
        video_start_s=fields["video_start_s"],
        video_end_s=fields["video_end_s"],
        cards=cards,
        path=rel,
    )


def _front_matter(
    lines: list[str], out: _Lines
) -> tuple[dict[str, str] | None, dict[str, int], int]:
    """Return (fields, field line numbers, index of the first body line)."""
    if not lines or lines[0].strip() != "---":
        out.add(1, "file must start with a '---' front-matter line")
        return None, {}, 0
    meta: dict[str, str] = {}
    meta_lines: dict[str, int] = {}
    for index in range(1, len(lines)):
        line_no = index + 1
        line = lines[index]
        if line.strip() == "---":
            for name in REQUIRED_FRONT_MATTER:
                if name not in meta:
                    out.add(1, f"front matter is missing {name!r}")
            return meta, meta_lines, index + 1
        if not line.strip():
            continue
        name, sep, value = line.partition(":")
        name, value = name.strip(), value.strip()
        if not sep:
            out.add(line_no, "front-matter lines must be 'name: value'")
        elif name not in FRONT_MATTER_NAMES:
            out.add(line_no, f"unknown front-matter field {name!r}")
        elif name in meta:
            out.add(line_no, f"front-matter field {name!r} repeated")
        else:
            meta[name] = value
            meta_lines[name] = line_no
    out.add(1, "front matter has no closing '---' line")
    return None, {}, 0


def code_flags(lines: Iterable[str]) -> Iterator[tuple[int, str, bool]]:
    """Yield `(index, line, in_code)`; fence marker lines count as code."""
    fence: str | None = None
    for index, line in enumerate(lines):
        match = FENCE_RE.match(line)
        if match:
            marker = match.group(1)
            if fence is None:
                fence = marker
            elif marker[0] == fence[0] and len(marker) >= len(fence):
                fence = None
            yield index, line, True
            continue
        yield index, line, fence is not None


def body_segments(body: str) -> list[tuple[bool, str]]:
    """Split a body into alternating `(is_code, text)` runs; fenced blocks keep their fences."""
    segments: list[tuple[bool, list[str]]] = []
    for _, line, in_code in code_flags(body.splitlines()):
        if segments and segments[-1][0] == in_code:
            segments[-1][1].append(line)
        else:
            segments.append((in_code, [line]))
    return [(is_code, "\n".join(lines)) for is_code, lines in segments]


def _split_body(lines: list[str], start: int) -> tuple[list[str], int | None]:
    """Body lines up to the first `<!-- cards -->` outside a code fence, and its line number."""
    for index, line, in_code in code_flags(lines[start:]):
        if not in_code and line.strip() == CARDS_MARKER:
            return lines[start : start + index], start + index + 1
    return lines[start:], None


def _outside_fences(lines: Iterable[str]) -> Iterator[tuple[int, str]]:
    for index, line, in_code in code_flags(lines):
        if not in_code:
            yield index, line


def prose_word_count(body: str) -> int:
    """Words outside code fences."""
    return sum(len(line.split()) for _, line in _outside_fences(body.splitlines()))


def _body_links(body_lines: list[str], start: int) -> Iterator[tuple[int, str]]:
    """Inline, autolink and reference-style link targets and bare URLs, outside code."""
    for index, line in _outside_fences(body_lines):
        text = INLINE_CODE_RE.sub("", line)
        seen: set[str] = set()
        for pattern in (LINK_RE, AUTOLINK_RE, REFERENCE_LINK_RE, BARE_URL_RE):
            for match in pattern.finditer(text):
                url = match.group(1)
                if url not in seen:
                    seen.add(url)
                    yield start + index + 1, url


# Cards


@dataclass
class _CardDraft:
    kind: str
    key: str
    line: int
    values: dict[str, tuple[str, int]] = field(default_factory=dict)
    options: list[tuple[str, bool, int]] = field(default_factory=list)


def _parse_cards(
    lines: list[str], marker_line: int | None, set_name: str, lesson_key: str, out: _Lines
) -> tuple[list[SeedCard], int]:
    """Valid cards, and the number of card blocks (valid or not) other than explain cards,
    which do not count toward a lesson's 3-8 cards."""
    if marker_line is None:
        return [], 0
    drafts: list[_CardDraft] = []
    for index in range(marker_line, len(lines)):
        line_no = index + 1
        line = lines[index].rstrip()
        if not line.strip():
            continue
        header = CARD_HEADER_RE.match(line)
        if header:
            kind, key = header.group(1), header.group(2)
            if kind not in CARD_KINDS or key is None:
                out.add(line_no, f"card header must be {HEADER_HELP}")
                drafts.append(_CardDraft(kind="invalid", key=key or "?", line=line_no))
                continue
            drafts.append(_CardDraft(kind=kind, key=key, line=line_no))
            continue
        if not drafts:
            out.add(line_no, f"expected a card header ({HEADER_HELP})")
            continue
        draft = drafts[-1]
        option = OPTION_RE.match(line)
        if option:
            draft.options.append((option.group(2).strip(), option.group(1) == "x", line_no))
            continue
        for prefix, name in (("Q:", "prompt"), ("A:", "answer"), ("Why:", "explanation")):
            if line.startswith(prefix):
                if name in draft.values:
                    out.add(line_no, f"card {draft.key}: {prefix} repeated")
                else:
                    draft.values[name] = (line[len(prefix) :].strip(), line_no)
                break
        else:
            out.add(
                line_no,
                f"card {draft.key}: unexpected line (expected Q:, A:, Why: "
                "or '- [x] ' / '- [ ] ' options)",
            )

    cards: list[SeedCard] = []
    seen: set[str] = set()
    explains = 0
    for draft in drafts:
        if draft.kind == "invalid":
            continue
        if draft.kind == "explain":
            explains += 1
            if explains > MAX_EXPLAIN_CARDS:
                out.add(draft.line, f"card {draft.key}: a lesson holds at most one explain card")
                continue
        if not SLUG_RE.match(draft.key):
            out.add(draft.line, f"card key {draft.key!r} must be a slug")
        if draft.key in seen:
            out.add(draft.line, f"card key {draft.key!r} repeated in this lesson")
        seen.add(draft.key)
        card = _card(draft, set_name, lesson_key, out)
        if card is not None:
            cards.append(card)
    return cards, sum(1 for draft in drafts if draft.kind != "explain")


def _card(draft: _CardDraft, set_name: str, lesson_key: str, out: _Lines) -> SeedCard | None:
    before = len(out.errors)
    card_type = CARD_KINDS[draft.kind]
    prompt, prompt_line = draft.values.get("prompt", ("", draft.line))
    explanation_value, explanation_line = draft.values.get("explanation", (None, draft.line))
    explanation = explanation_value or None
    options: list[str] | None = None
    answer_line = draft.line
    skip_answer_rule = False
    label = f"card {draft.key}"

    if card_type in ("recall", "explain_back"):
        answer, answer_line = draft.values.get("answer", ("", draft.line))
        if draft.options:
            options = [text for text, _, _ in draft.options]
        if card_type == "recall" and len(answer) > MAX_RECALL_ANSWER:
            out.add(
                answer_line,
                f"{label}: answer has {len(answer)} characters; a recall "
                f"answer must be at most {MAX_RECALL_ANSWER} (typed on a phone)",
            )
        if card_type == "explain_back" and len(answer) > MAX_EXPLAIN_ANSWER:
            out.add(
                answer_line,
                f"{label}: answer has {len(answer)} characters; an explain "
                f"answer must be at most {MAX_EXPLAIN_ANSWER}",
            )
    else:
        if "answer" in draft.values:
            out.add(
                draft.values["answer"][1],
                f"{label}: an mcq card marks its answer with '- [x] ', not 'A:'",
            )
        options = [text for text, _, _ in draft.options]
        marked = [text for text, checked, _ in draft.options if checked]
        answer = marked[0] if len(marked) == 1 else ""
        if len(marked) != 1:
            out.add(
                draft.line,
                f"{label}: answer: exactly one option must be marked '- [x] ' "
                f"(found {len(marked)})",
            )
            skip_answer_rule = True

    options_line = draft.options[0][2] if draft.options else draft.line
    field_lines = {
        "prompt": prompt_line,
        "answer": answer_line,
        "options": options_line,
        "type": draft.line,
        "explanation": explanation_line,
    }
    fields = {"type": card_type, "prompt": prompt, "answer": answer, "options": options}
    api_option_errors = False
    for name, message in card_errors(fields):
        if name == "answer" and skip_answer_rule:
            continue
        api_option_errors |= name == "options"
        out.add(field_lines.get(name, draft.line), f"{label}: {name} {message}")

    for name, value in (("prompt", prompt), ("answer", answer), ("explanation", explanation)):
        if value is not None and len(value) > MAX_CARD_TEXT:
            out.add(
                field_lines[name], f"{label}: {name} must be at most {MAX_CARD_TEXT} characters"
            )
    if card_type == "multiple_choice" and not api_option_errors:
        if not MIN_SEED_OPTIONS <= len(draft.options) <= MAX_SEED_OPTIONS:
            out.add(
                options_line,
                f"{label}: options: an mcq card needs {MIN_SEED_OPTIONS}-"
                f"{MAX_SEED_OPTIONS} options (has {len(draft.options)})",
            )
        for text, _, line_no in draft.options:
            limit = min(MAX_SEED_OPTION, MAX_OPTION)
            if len(text) > limit:
                out.add(
                    line_no, f"{label}: options: each option must be at most {limit} characters"
                )

    if len(out.errors) != before:
        return None
    return SeedCard(
        key=draft.key,
        seed_key=f"{set_name}/{lesson_key}/{draft.key}",
        type=card_type,
        prompt=prompt,
        answer=answer,
        options=options,
        explanation=explanation,
        line=draft.line,
    )


def _check_unique_prompts(lessons: list[SeedLesson], errors: list[SeedError]) -> None:
    seen: dict[str, str] = {}
    for lesson in lessons:
        for card in lesson.cards:
            if card.prompt in seen:
                errors.append(
                    SeedError(
                        lesson.path,
                        card.line,
                        f"card {card.key}: prompt repeats card {seen[card.prompt]}",
                    )
                )
            else:
                seen[card.prompt] = f"{lesson.key}/{card.key}"
