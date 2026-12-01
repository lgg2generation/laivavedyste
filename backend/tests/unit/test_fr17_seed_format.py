"""FR-17: the seed format parser and validator (stdlib only)."""

import shutil
from pathlib import Path

import pytest

from learn_backend import content_rules
from learn_backend.seeding.format import SeedError, load_seed

FIXTURES = Path(__file__).parent / "fixtures" / "seed"


def _errors(folder: str | Path) -> list[SeedError]:
    seed_set, errors = load_seed(folder if isinstance(folder, Path) else FIXTURES / folder)
    assert seed_set is None
    assert errors
    return errors


def _lines(errors: list[SeedError]) -> list[str]:
    return [str(error) for error in errors]


def test_fr17_valid_fixture_loads() -> None:
    seed_set, errors = load_seed(FIXTURES / "valid")

    assert errors == []
    assert seed_set is not None
    assert seed_set.name == "fixture"
    assert [(t.slug, t.kind, t.position) for t in seed_set.topics] == [("phase-1", "phase", 1)]
    assert [(lesson.key, lesson.position) for lesson in seed_set.lessons] == [
        ("tokens", 1),
        ("context", 2),
        ("sampling", 3),
    ]
    assert [len(lesson.cards) for lesson in seed_set.lessons] == [3, 4, 3]
    tokens = seed_set.lessons[0]
    assert tokens.seed_key == "fixture/tokens"
    assert tokens.type == "text"
    assert tokens.source_url == "https://example.com/docs"
    assert tokens.body_md is not None and tokens.body_md.startswith("# Tokens")
    mcq = tokens.cards[2]
    assert mcq.seed_key == "fixture/tokens/ratio"
    assert mcq.type == "multiple_choice"
    assert mcq.options == ["250", "750", "3000"]
    assert mcq.answer == "750"
    assert mcq.explanation == "About 0.75 words per token."
    recall = tokens.cards[0]
    assert (recall.type, recall.answer, recall.options, recall.explanation) == (
        "recall",
        "Tokens",
        None,
        None,
    )


def test_fr17_code_fence_with_cards_marker_does_not_end_the_body() -> None:
    seed_set, errors = load_seed(FIXTURES / "valid")

    assert errors == []
    assert seed_set is not None
    context = seed_set.lessons[1]
    assert "```text\n<!-- cards -->\n```" in (context.body_md or "")
    assert context.cards[0].key == "window-size"


def test_fr17_a_malformed_card_fails_with_its_file_and_line() -> None:
    folder = FIXTURES / "malformed-card"
    errors = _lines(_errors(folder))
    path = f"{folder}/02-context.md"

    mcq = [line for line in errors if line.startswith(f"{path}:31:")]
    assert len(mcq) == 1
    assert "cost-growth" in mcq[0] and "answer" in mcq[0]
    recall = [line for line in errors if line.startswith(f"{path}:40:")]
    assert len(recall) == 1
    assert "answer" in recall[0]
    assert len(errors) == 2, errors


@pytest.mark.parametrize(
    ("folder", "field", "line"),
    [
        ("empty-body", "body_md", 7),
        ("long-title", "title", 4),
        ("seven-options", "options", 25),
        ("key-mismatch", "key", 2),
    ],
)
def test_fr17_the_api_rules_apply_to_seed_files(folder: str, field: str, line: int) -> None:
    errors = _errors(folder)

    assert len(errors) == 1, _lines(errors)
    assert str(errors[0]).startswith(f"{FIXTURES / folder}/01-tokens.md:{line}:")
    assert field in errors[0].message


def test_fr17_the_api_rule_functions_reject_the_same_cases() -> None:
    assert content_rules.lesson_errors({"type": "text", "body_md": ""})
    seven = [f"option {i}" for i in range(7)]
    assert content_rules.card_errors(
        {"type": "multiple_choice", "prompt": "Q", "answer": "option 0", "options": seven}
    )
    assert len("T" * 201) == content_rules.MAX_TITLE + 1


SEED_RULE_CASES = {
    "01-long-answer.md": (17, "61 characters"),
    "02-duplicate-key.md": (19, "'same' repeated"),
    "03-two-cards.md": (13, "2 cards"),
    "04-http-link.md": (11, "http://example.com"),
    "05-no-source.md": (1, "'source'"),
}


def test_fr17_seed_rules_stricter_than_the_api() -> None:
    folder = FIXTURES / "seed-rules"
    errors = _errors(folder)

    by_file = {Path(error.path).name: error for error in errors}
    assert len(errors) == len(SEED_RULE_CASES), _lines(errors)
    for name, (line, text) in SEED_RULE_CASES.items():
        assert by_file[name].line == line, str(by_file[name])
        assert text in by_file[name].message


def test_fr17_seed_rule_lessons_fixed_are_valid(tmp_path: Path) -> None:
    folder = tmp_path / "fixed"
    shutil.copytree(FIXTURES / "seed-rules", folder)

    def fix(name: str, old: str, new: str) -> None:
        path = folder / name
        text = path.read_text()
        assert old in text
        path.write_text(text.replace(old, new, 1))

    fix("01-long-answer.md", "A: " + "y" * 61, "A: " + "y" * 60)
    fix("02-duplicate-key.md", "### recall same\nQ: Second", "### recall same-two\nQ: Second")
    fix("03-two-cards.md", "A: Two\n", "A: Two\n\n### recall c3\nQ: Two-card lesson third?\nA: 3\n")
    fix("04-http-link.md", "(http://example.com)", "(https://example.com)")
    fix("05-no-source.md", "title: Tokens\n", "title: Tokens\nsource: https://example.com/a\n")

    seed_set, errors = load_seed(folder)
    assert errors == []
    assert seed_set is not None


def test_fr17_json_syntax_error_reports_its_line() -> None:
    folder = FIXTURES / "bad-json"
    errors = _errors(folder)

    assert len(errors) == 1
    assert str(errors[0]).startswith(f"{folder}/seed.json:3:")
    assert "JSON" in errors[0].message


def test_fr17_missing_manifest_is_a_content_error() -> None:
    folder = FIXTURES / "no-manifest"
    errors = _errors(folder)

    assert [str(e).split(" ")[0] for e in errors] == [f"{folder}/seed.json:0:"]


def test_fr17_a_stray_file_is_an_error(tmp_path: Path) -> None:
    folder = tmp_path / "stray"
    shutil.copytree(FIXTURES / "valid", folder)
    (folder / "notes.txt").write_text("todo")

    errors = _errors(folder)
    assert [str(e) for e in errors] == [
        f"{folder}/notes.txt:0: unexpected file: expected seed.json or NN-<key>.md"
    ]


def test_fr17_prompts_are_unique_in_the_set(tmp_path: Path) -> None:
    folder = tmp_path / "dup-prompt"
    shutil.copytree(FIXTURES / "valid", folder)
    path = folder / "03-sampling.md"
    path.write_text(
        path.read_text().replace(
            "Q: What does a stop sequence do?",
            "Q: What unit do LLM APIs count limits and prices in?",
        )
    )

    errors = _errors(folder)
    assert len(errors) == 1
    assert errors[0].path.endswith("03-sampling.md")
    assert "prompt repeats card tokens/token-unit" in errors[0].message


def test_fr17_missing_directory() -> None:
    seed_set, errors = load_seed(FIXTURES / "does-not-exist")

    assert seed_set is None
    assert len(errors) == 1 and errors[0].line == 0


def _edited(tmp_path: Path, old: str, new: str, name: str = "01-tokens.md") -> Path:
    folder = tmp_path / "edited"
    shutil.copytree(FIXTURES / "valid", folder)
    path = folder / name
    text = path.read_text()
    assert old in text
    path.write_text(text.replace(old, new, 1))
    return folder


def test_fr17_a_file_that_is_not_utf8_is_an_error(tmp_path: Path) -> None:
    folder = tmp_path / "latin1"
    shutil.copytree(FIXTURES / "valid", folder)
    (folder / "02-context.md").write_bytes(
        "---\nkey: context\ntitle: Konteksto langas ė\n".encode("utf-16")
    )

    errors = _errors(folder)
    assert [str(e) for e in errors] == [f"{folder}/02-context.md:0: not valid UTF-8"]


def test_fr17_a_manifest_that_is_not_utf8_is_an_error(tmp_path: Path) -> None:
    folder = tmp_path / "latin1"
    shutil.copytree(FIXTURES / "valid", folder)
    (folder / "seed.json").write_bytes(b'{"set": "fixture\xe9"}')

    errors = _errors(folder)
    assert [str(e) for e in errors] == [f"{folder}/seed.json:0: not valid UTF-8"]


def test_fr17_a_long_explanation_is_reported_on_its_why_line(tmp_path: Path) -> None:
    folder = _edited(
        tmp_path,
        "Why: Greedy decoding.",
        "Why: " + "x" * (content_rules.MAX_CARD_TEXT + 1),
    )

    errors = _errors(folder)
    assert len(errors) == 1
    assert (errors[0].line, "explanation" in errors[0].message) == (22, True)


@pytest.mark.parametrize(
    ("source", "text"),
    [("ftp://example.com/docs", "source_url"), ("http://example.com/docs", "https://")],
)
def test_fr17_a_bad_source_is_reported_once(tmp_path: Path, source: str, text: str) -> None:
    folder = _edited(tmp_path, "source: https://example.com/docs", f"source: {source}")

    errors = _errors(folder)
    assert len(errors) == 1, [str(e) for e in errors]
    assert (errors[0].line, text in errors[0].message) == (5, True)


def test_fr17_reference_links_and_bare_urls_must_be_https(tmp_path: Path) -> None:
    folder = _edited(
        tmp_path,
        "See the [tokenizer](https://example.com/tokenizer).\n",
        "See the [tokenizer][ref], https://example.com/ok and http://example.com/bare.\n"
        "Run `curl http://localhost:8000/health` locally.\n\n"
        "[ref]: http://example.com/ref\n",
    )

    errors = _errors(folder)
    assert sorted((e.line, e.message) for e in errors) == [
        (11, "link 'http://example.com/bare' must be https://"),
        (14, "link 'http://example.com/ref' must be https://"),
    ]
