"""FR-13: a pipeline draft must read like a seed lesson before it reaches the inbox."""

import copy
from typing import Any

import pytest

from learn_backend.content_quality import draft_errors, undated_volatile
from learn_backend.seeding.format import prose_word_count

FILLER = (
    "The Model Context Protocol lets an application expose tools and data to a model "
    "through one shared interface, so each integration is written once. "
)


def prose(words: int) -> str:
    """`words` words of prose split into paragraphs of at most 60 words."""
    pool = FILLER.split()
    tokens = [pool[i % len(pool)] for i in range(words)]
    paragraphs = [" ".join(tokens[i : i + 60]) for i in range(0, words, 60)]
    return "\n\n".join(paragraphs)


def body(words: int = 400, key_points: bool = True, extra: str = "") -> str:
    """A body with exactly `words` words of prose besides `extra`."""
    tail = "## Key points\n\n- one shared interface\n- write once" if key_points else ""
    head = "## What changed\n\nSee [the spec](https://example.com/spec)."
    used = prose_word_count(head) + (prose_word_count(tail) if tail else 0)
    return "\n\n".join(part for part in (head, prose(words - used), extra, tail) if part)


def valid_draft() -> dict[str, Any]:
    return {
        "title": "MCP spec update",
        "body_md": body(),
        "cards": [
            {"type": "recall", "prompt": "What does MCP standardise?", "answer": "Tool access"},
            {
                "type": "recall",
                "prompt": "Why use one interface?",
                "answer": "Write it once",
                "explanation": "Each integration serves every client.",
            },
            {
                "type": "multiple_choice",
                "prompt": "Which layer does MCP define?",
                "answer": "Tool interface",
                "options": ["Tool interface", "Model weights", "GPU drivers"],
            },
        ],
    }


def test_fr13_the_fixture_draft_has_400_words_of_prose() -> None:
    assert prose_word_count(valid_draft()["body_md"]) == 400


def test_fr13_a_valid_draft_has_no_errors() -> None:
    assert draft_errors(valid_draft()) == []


def _with(change: Any) -> dict[str, Any]:
    draft = copy.deepcopy(valid_draft())
    change(draft)
    return draft


def _set_body(**kwargs: Any) -> Any:
    return lambda d: d.update(body_md=body(**kwargs))


def _add_cards(n: int, kind: str = "recall") -> Any:
    def change(d: dict[str, Any]) -> None:
        for i in range(n):
            card: dict[str, Any] = {"type": kind, "prompt": f"Extra {i}?", "answer": "A"}
            if kind == "multiple_choice":
                card["options"] = ["A", "B", "C"]
            d["cards"].append(card)

    return change


def _set_card(index: int, **fields: Any) -> Any:
    return lambda d: d["cards"][index].update(fields)


@pytest.mark.parametrize(
    ("change", "rule"),
    [
        (_set_body(words=249), "words"),
        (_set_body(words=701), "words"),
        (_set_body(key_points=False), "Key points"),
        (_add_cards(3), "cards"),
        (lambda d: d["cards"].pop(), "cards"),
        (_add_cards(1, "multiple_choice"), "multiple_choice"),
        (_set_card(1, prompt="What does MCP standardise?"), "prompt"),
        (_set_card(2, options=["Tool interface", "Model weights"]), "options"),
        (_set_card(2, options=["Tool interface", "Model weights", "x" * 121]), "options"),
        (_set_card(2, answer="Not an option"), "answer"),
        (_set_card(0, answer="a" * 61), "answer"),
        (_set_body(extra="Read [this](http://example.com) too."), "https"),
        (_set_body(extra="See <http://example.com/x> too."), "https"),
        (_set_body(extra="![diagram](https://example.com/d.png)"), "image"),
        (_set_body(extra='<img src="https://example.com/d.png">'), "image"),
        (_set_body(extra="Haiku 4 costs $1 per 1M tokens."), "as of"),
        (_set_card(0, answer="Claude 4 pricing"), "as of"),
        (lambda d: d.update(title=""), "title"),
        (lambda d: d.update(body_md="   "), "body_md"),
    ],
)
def test_fr13_draft_quality_rules(change: Any, rule: str) -> None:
    errors = draft_errors(_with(change))

    assert errors, rule
    assert any(rule.lower() in error.lower() for error in errors), errors


def test_fr13_a_dated_volatile_fact_passes() -> None:
    draft = _with(_set_body(extra="Haiku 4 costs $1 per 1M tokens (as of December 2026)."))

    assert draft_errors(draft) == []


def test_fr13_code_blocks_do_not_count_as_prose_or_links() -> None:
    code = "```python\nurl = 'http://localhost:8000'\nprice = '$1'\n```"

    assert draft_errors(_with(_set_body(extra=code))) == []


def test_fr13_the_recall_answer_error_names_the_length() -> None:
    errors = draft_errors(_with(_set_card(0, answer="a" * 61)))

    assert any("61" in e and "60" in e for e in errors), errors


@pytest.mark.parametrize(
    ("text", "undated"),
    [
        ("Haiku 4 costs $1 per 1M tokens.", True),
        ("Haiku 4 costs $1 per 1M tokens (as of December 2026).", False),
        ("Haiku 4 is fast as of 2026.", False),
        ("Haiku 4 is fast as of late 2026.", False),
        ("Haiku 4 is fast as of mid-2026.", False),
        ("Haiku 4 is fast as of early 2027.", False),
        ("Haiku 4 is fast as of Decembre 2026.", True),
        ("Output tokens cost more than input tokens.", False),
    ],
)
def test_fr13_volatile_facts_need_a_date(text: str, undated: bool) -> None:
    assert undated_volatile(text) is undated
