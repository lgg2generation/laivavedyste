"""FR-17: the real Phase 1 seed set — volume, structure and dated volatile facts."""

import ast
import re
from pathlib import Path

import pytest

from learn_backend.seeding.format import SeedSet, load_seed

PHASE1 = Path(__file__).resolve().parents[2] / "seed" / "phase1"
DATED = "as of late 2026"
VOLATILE = re.compile(
    r"\$\d|per 1M tokens|claude-[a-z0-9.-]*\d|gpt-\d|gemini-\d|llama-?\d|mistral-[a-z]*-?\d"
    r"|o\d-(mini|pro)",
    re.IGNORECASE,
)
FENCE = re.compile(r"^\s{0,3}(`{3,}|~{3,})")
PYTHON_FENCE = re.compile(r"^```python\n(.*?)^```", re.MULTILINE | re.DOTALL)


def undated_volatile(text: str) -> bool:
    """True if `text` states a price or model version without saying when it was true."""
    return bool(VOLATILE.search(text)) and DATED not in text.lower()


def prose_paragraphs(body: str) -> list[str]:
    """Blank-line separated paragraphs, with fenced code blocks left out."""
    kept: list[str] = []
    fence: str | None = None
    for line in body.splitlines():
        match = FENCE.match(line)
        if match:
            marker = match.group(1)
            if fence is None:
                fence = marker
            elif marker[0] == fence[0] and len(marker) >= len(fence):
                fence = None
            kept.append("")
            continue
        kept.append("" if fence is not None else line)
    return [p for p in re.split(r"\n\s*\n", "\n".join(kept)) if p.strip()]


@pytest.fixture(scope="module")
def phase1() -> SeedSet:
    seed_set, errors = load_seed(PHASE1)
    assert errors == [], "\n".join(str(error) for error in errors)
    assert seed_set is not None
    return seed_set


@pytest.mark.parametrize(
    "text",
    [
        "GPT-4o costs $2.50 per 1M tokens.",
        "Use claude-sonnet-4-5 for grading.",
        "gemini-2.5-pro has a large window.",
        "Llama3 runs locally; so does mistral-large-2.",
        "o3-mini is a reasoning model.",
        "Input costs 3 USD per 1M tokens.",
    ],
)
def test_fr17_volatile_fact_without_date_fails(text: str) -> None:
    assert undated_volatile(text)
    assert not undated_volatile(f"{text[:-1]} (as of late 2026).")


@pytest.mark.parametrize(
    "text",
    ["Output tokens cost more than input tokens.", "Use the smallest model that passes."],
)
def test_fr17_text_without_volatile_facts_passes(text: str) -> None:
    assert not undated_volatile(text)


def test_fr17_prose_paragraphs_skip_code_fences() -> None:
    body = "First $1 paragraph.\n\n```sql\nSELECT $1;\n\nSELECT 2;\n```\n\nLast."

    assert prose_paragraphs(body) == ["First $1 paragraph.", "Last."]


def test_fr17_the_phase1_seed_is_valid_and_within_its_volume(phase1: SeedSet) -> None:
    assert [(topic.slug, topic.kind) for topic in phase1.topics] == [("phase-1", "phase")]
    assert 12 <= len(phase1.lessons) <= 15
    assert {lesson.type for lesson in phase1.lessons} == {"text"}
    for lesson in phase1.lessons:
        assert lesson.source_url is not None and lesson.source_url.startswith("https://")
        assert 3 <= len(lesson.cards) <= 8, lesson.key
    cards = phase1.cards
    assert 70 <= len(cards) <= 90
    share = sum(card.type == "multiple_choice" for card in cards) / len(cards)
    assert 0.10 <= share <= 0.35, share


def test_fr17_every_lesson_has_key_points(phase1: SeedSet) -> None:
    missing = [
        lesson.key
        for lesson in phase1.lessons
        if not re.search(r"^## Key points\s*$", lesson.body_md or "", re.MULTILINE)
    ]
    assert missing == []


def test_fr17_python_examples_parse(phase1: SeedSet) -> None:
    fences = 0
    for lesson in phase1.lessons:
        for match in PYTHON_FENCE.finditer(lesson.body_md or ""):
            fences += 1
            try:
                ast.parse(match.group(1))
            except SyntaxError as exc:
                pytest.fail(f"{lesson.path}: python example does not parse: {exc}")
    assert fences > 0


def test_fr17_volatile_facts_are_dated(phase1: SeedSet) -> None:
    undated = [
        f"{lesson.path}: {paragraph[:80]!r}"
        for lesson in phase1.lessons
        for paragraph in prose_paragraphs(lesson.body_md or "")
        if undated_volatile(paragraph)
    ]
    for lesson in phase1.lessons:
        for card in lesson.cards:
            text = " ".join(
                [card.prompt, card.answer, *(card.options or []), card.explanation or ""]
            )
            if undated_volatile(text):
                undated.append(f"{lesson.path}: card {card.key}")
    assert undated == []
