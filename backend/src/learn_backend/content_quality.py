"""Quality rules for lesson drafts written by the news pipeline (stdlib only, FR-13).

The same rules as the seed where they apply (design §7), so a news lesson reads
like a seed lesson: the API's own lesson and card rules, ~3 minutes of prose
(250-700 words), a `## Key points` heading, 3-5 short cards with at most one
multiple choice, `https://` links only, no images, and every volatile fact
(prices, model versions) dated with "as of ...". Each error names its rule;
the messages go back to the model in the repair call, so they hold no secret.
"""

import re
from collections.abc import Iterator, Mapping
from typing import Any

from learn_backend.content_rules import card_errors, lesson_errors
from learn_backend.seeding.format import (
    AUTOLINK_RE,
    BARE_URL_RE,
    INLINE_CODE_RE,
    LINK_RE,
    MAX_RECALL_ANSWER,
    MAX_SEED_OPTION,
    MAX_SEED_OPTIONS,
    MIN_SEED_OPTIONS,
    REFERENCE_LINK_RE,
    body_segments,
    code_flags,
    prose_word_count,
)

# Prices and model versions: true only for a while, so they must carry a date.
VOLATILE = re.compile(
    r"\$\d"
    r"|per (?:1M|million) (?:input |output )?tokens"
    r"|/\s?MTok"
    r"|claude[ -](?:[a-z]+[ -])?\d"
    r"|(?:sonnet|opus|haiku|fable|mythos)[ -]\d"
    r"|gpt[ -]\d"
    r"|gemini[ -]\d"
    r"|llama[ -]?\d"
    r"|mistral[ -](?:[a-z]+[ -])?\d"
    r"|\bo\d\b"
    r"|embedding-\d",
    re.IGNORECASE,
)
_MONTHS = "January|February|March|April|May|June|July|August|September|October|November|December"
DATED = re.compile(rf"\bas of (?:early |mid-|late )?(?:(?:{_MONTHS}) )?20\d\d\b", re.IGNORECASE)

MIN_WORDS, MAX_WORDS = 250, 700
MIN_CARDS, MAX_CARDS = 3, 5
MAX_MULTIPLE_CHOICE = 1
KEY_POINTS_RE = re.compile(r"^\s{0,3}##\s+Key points\s*#*\s*$", re.IGNORECASE)
IMAGE_RE = re.compile(r"!\[[^\]]*\]\s*[(\[]|<img\b", re.IGNORECASE)
_PARAGRAPH_SPLIT_RE = re.compile(r"\n\s*\n")


def undated_volatile(text: str) -> bool:
    """True if `text` states a price or model version without saying when it was true."""
    return bool(VOLATILE.search(text)) and not DATED.search(text)


def _prose_lines(body: str) -> Iterator[str]:
    for _, line, in_code in code_flags(body.splitlines()):
        if not in_code:
            yield line


def _paragraphs(body: str) -> Iterator[str]:
    for is_code, text in body_segments(body):
        if not is_code:
            yield from (p.strip() for p in _PARAGRAPH_SPLIT_RE.split(text) if p.strip())


def _links(body: str) -> Iterator[str]:
    for line in _prose_lines(body):
        text = INLINE_CODE_RE.sub("", line)
        for pattern in (LINK_RE, AUTOLINK_RE, REFERENCE_LINK_RE, BARE_URL_RE):
            for match in pattern.finditer(text):
                yield match.group(1)


def _body_errors(body: str) -> list[str]:
    errors: list[str] = []
    words = prose_word_count(body)
    if not MIN_WORDS <= words <= MAX_WORDS:
        errors.append(f"body_md: {words} words of prose, needs {MIN_WORDS}-{MAX_WORDS} words")
    if not any(KEY_POINTS_RE.match(line) for line in _prose_lines(body)):
        errors.append("body_md: needs a '## Key points' heading")
    bad_links = sorted({url for url in _links(body) if not url.lower().startswith("https://")})
    if bad_links:
        errors.append(f"body_md: links must use https:// ({len(bad_links)} do not)")
    if any(IMAGE_RE.search(line) for line in _prose_lines(body)):
        errors.append("body_md: no images (Markdown image or <img>) allowed")
    undated = sum(1 for paragraph in _paragraphs(body) if undated_volatile(paragraph))
    if undated:
        errors.append(
            f"body_md: {undated} paragraph(s) state a price or model version without "
            "'as of <month> <year>'"
        )
    return errors


def _card_rule_errors(index: int, card: Mapping[str, Any]) -> list[str]:
    where = f"cards[{index}]"
    errors = [f"{where}.{field}: {message}" for field, message in card_errors(card)]
    answer = card.get("answer")
    if card.get("type") == "recall" and isinstance(answer, str):
        length = len(answer.strip())
        if length > MAX_RECALL_ANSWER:
            errors.append(
                f"{where}.answer: recall answer is {length} characters, at most {MAX_RECALL_ANSWER}"
            )
    options = card.get("options")
    if card.get("type") == "multiple_choice" and isinstance(options, list):
        if not MIN_SEED_OPTIONS <= len(options) <= MAX_SEED_OPTIONS:
            errors.append(
                f"{where}.options: {len(options)} options, needs "
                f"{MIN_SEED_OPTIONS}-{MAX_SEED_OPTIONS}"
            )
        if any(isinstance(o, str) and len(o) > MAX_SEED_OPTION for o in options):
            errors.append(f"{where}.options: each option at most {MAX_SEED_OPTION} characters")
    text = " ".join(
        str(part)
        for part in (
            card.get("prompt"),
            answer,
            *(options if isinstance(options, list) else []),
            card.get("explanation"),
        )
        if part
    )
    if undated_volatile(text):
        errors.append(f"{where}: states a price or model version without 'as of <month> <year>'")
    return errors


def draft_errors(draft: Mapping[str, Any]) -> list[str]:
    """Every rule the draft breaks; `[]` means it may become an inbox lesson."""
    body = draft.get("body_md")
    errors = [
        f"{field}: {message}" for field, message in lesson_errors({"type": "text", "body_md": body})
    ]
    title = draft.get("title")
    if not isinstance(title, str) or not title.strip():
        errors.append("title: is required")
    if isinstance(body, str) and body.strip():
        errors.extend(_body_errors(body))

    cards = draft.get("cards")
    cards = cards if isinstance(cards, list) else []
    if not MIN_CARDS <= len(cards) <= MAX_CARDS:
        errors.append(f"cards: {len(cards)} cards, needs {MIN_CARDS}-{MAX_CARDS}")
    choices = sum(1 for card in cards if card.get("type") == "multiple_choice")
    if choices > MAX_MULTIPLE_CHOICE:
        errors.append(f"cards: {choices} multiple_choice cards, at most {MAX_MULTIPLE_CHOICE}")
    seen: set[str] = set()
    for index, card in enumerate(cards):
        prompt = " ".join(str(card.get("prompt", "")).lower().split())
        if prompt in seen:
            errors.append(f"cards[{index}].prompt: repeats an earlier prompt")
        seen.add(prompt)
        errors.extend(_card_rule_errors(index, card))
    return errors
