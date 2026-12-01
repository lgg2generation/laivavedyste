"""FR-17 / FR-23: explain-back cards in seed files (stdlib only)."""

import shutil
from pathlib import Path

import pytest

from learn_backend.seeding.format import MAX_EXPLAIN_ANSWER, SeedError, load_seed

VALID = Path(__file__).parent / "fixtures" / "seed" / "valid"
LAST_CARD = "Why: About 0.75 words per token."


def explain_block(
    key: str = "why-tokens", answer: str = "Point one; point two.", extra: str = ""
) -> str:
    return (
        f"\n\n### explain {key}\nQ: Explain, as to a colleague, why prices are per token ({key}).\n"
        f"A: {answer}\n{extra}"
    )


def _folder(tmp_path: Path, addition: str) -> Path:
    folder = tmp_path / "seed"
    shutil.copytree(VALID, folder)
    path = folder / "01-tokens.md"
    text = path.read_text()
    assert LAST_CARD in text
    path.write_text(text.replace(LAST_CARD, LAST_CARD + addition, 1))
    return folder


def _line_of(folder: Path, needle: str) -> int:
    lines = (folder / "01-tokens.md").read_text().splitlines()
    return next(i for i, line in enumerate(lines, start=1) if needle in line)


def _only_error(folder: Path) -> SeedError:
    seed_set, errors = load_seed(folder)
    assert seed_set is None
    assert len(errors) == 1, [str(e) for e in errors]
    return errors[0]


def test_fr17_an_explain_card_loads(tmp_path: Path) -> None:
    folder = _folder(
        tmp_path, explain_block(answer="a" * MAX_EXPLAIN_ANSWER, extra="Why: See 1.\n")
    )

    seed_set, errors = load_seed(folder)

    assert errors == []
    assert seed_set is not None
    card = seed_set.lessons[0].cards[-1]
    assert (card.type, card.answer, card.options, card.explanation) == (
        "explain_back",
        "a" * 400,
        None,
        "See 1.",
    )
    assert card.seed_key == "fixture/tokens/why-tokens"


@pytest.mark.parametrize(
    ("addition", "needle", "field"),
    [
        (explain_block(answer="a" * (MAX_EXPLAIN_ANSWER + 1)), "A: aaa", "answer"),
        (explain_block(answer=""), "### explain", "answer"),
        (explain_block(extra="- [x] option\n"), "- [x] option", "options"),
    ],
)
def test_fr17_explain_card_errors(tmp_path: Path, addition: str, needle: str, field: str) -> None:
    folder = _folder(tmp_path, addition)

    error = _only_error(folder)

    assert error.path == f"{folder}/01-tokens.md"
    assert field in error.message
    if needle != "### explain":
        assert error.line == _line_of(folder, needle)


def test_fr17_at_most_one_explain_card_per_lesson(tmp_path: Path) -> None:
    folder = _folder(tmp_path, explain_block("first") + explain_block("second"))

    error = _only_error(folder)

    assert error.line == _line_of(folder, "### explain second")
    assert "explain" in error.message


def test_fr17_an_explain_card_does_not_count_toward_the_card_limit(tmp_path: Path) -> None:
    recalls = "".join(
        f"\n\n### recall extra-{i}\nQ: Extra question number {i}?\nA: Answer {i}" for i in range(5)
    )
    folder = _folder(tmp_path, recalls + explain_block())

    seed_set, errors = load_seed(folder)

    assert errors == [], [str(e) for e in errors]
    assert seed_set is not None
    assert len(seed_set.lessons[0].cards) == 9

    too_many = _folder(tmp_path / "x", recalls + "\n\n### recall extra-9\nQ: Ninth?\nA: Nine")
    assert "cards" in _only_error(too_many).message
