"""Seed fixtures for tests/db and tests/api (import as `from seedhelpers import ...`)."""

import shutil
from pathlib import Path

from learn_backend.seeding.format import SeedSet, load_seed

FIXTURES = Path(__file__).parent / "unit" / "fixtures" / "seed"
VALID = FIXTURES / "valid"


def load(folder: Path = VALID) -> SeedSet:
    seed_set, errors = load_seed(folder)
    assert errors == [], [str(error) for error in errors]
    assert seed_set is not None
    return seed_set


def edited_copy(tmp_path: Path, edits: dict[str, list[tuple[str, str]]]) -> Path:
    """Copy the valid fixture and apply `(old, new)` text replacements per file name."""
    folder = tmp_path / "edited"
    shutil.copytree(VALID, folder)
    for name, replacements in edits.items():
        path = folder / name
        text = path.read_text()
        for old, new in replacements:
            assert old in text, f"{old!r} not in {name}"
            text = text.replace(old, new, 1)
        path.write_text(text)
    return folder


# A card block of 01-tokens.md, and the same card with its type changed to mcq.
TOKEN_UNIT_RECALL = (
    "### recall token-unit\nQ: What unit do LLM APIs count limits and prices in?\nA: Tokens\n"
)
TOKEN_UNIT_MCQ = (
    "### mcq token-unit\nQ: What unit do LLM APIs count limits and prices in?\n"
    "- [x] Tokens\n- [ ] Words\n- [ ] Characters\n"
)

# The last card of 02-context.md (the lesson keeps 3 cards without it).
BUDGET_CARD = (
    "\n### recall budget\nQ: What must max_tokens plus the prompt fit into?\n"
    "A: Input plus output tokens\nWhy: Same window.\n"
)
