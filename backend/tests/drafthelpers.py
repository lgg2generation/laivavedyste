"""Lesson-draft builders shared by unit and DB tests (stdlib only; import as
`from drafthelpers import ...`)."""

from typing import Any

from learn_backend.seeding.format import prose_word_count

FILLER = (
    "The Model Context Protocol lets an application expose tools and data to a model "
    "through one shared interface so each integration is written once and reused"
)
HEAD = "## What changed\n\nSee [the spec](https://example.com/spec)."
KEY_POINTS = "## Key points\n\n- one shared interface\n- write once"


def words(n: int, seed: str = "") -> str:
    """`n` words of filler; a different `seed` gives different text."""
    pool = (seed + " " + FILLER).split() if seed else FILLER.split()
    return " ".join(pool[i % len(pool)] for i in range(n))


def prose(n: int, seed: str = "") -> str:
    """`n` words split into paragraphs of at most 60 words."""
    tokens = words(n, seed).split()
    return "\n\n".join(" ".join(tokens[i : i + 60]) for i in range(0, n, 60))


def body(words: int = 400, key_points: bool = True, extra: str = "") -> str:
    """A lesson body with exactly `words` words of prose besides `extra`."""
    tail = KEY_POINTS if key_points else ""
    used = prose_word_count(HEAD) + (prose_word_count(tail) if tail else 0)
    return "\n\n".join(part for part in (HEAD, prose(words - used), extra, tail) if part)


CARDS: list[dict[str, Any]] = [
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
    {"type": "recall", "prompt": "Who hosts an MCP server?", "answer": "The tool owner"},
    {"type": "recall", "prompt": "What does a client list?", "answer": "Tools"},
]


def valid_draft(cards: int = 4, title: str = "MCP spec update") -> dict[str, Any]:
    """A draft that passes `content_quality.draft_errors` (3-5 cards, one of them MCQ)."""
    return {
        "title": title,
        "body_md": body(),
        "cards": [dict(card) for card in CARDS[:cards]],
    }
