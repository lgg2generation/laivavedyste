"""FR-24 / SEC-01: the grading prompt, schema, blocks and suggested rating (stdlib)."""

import pytest

from learn_backend.grading.prompts import (
    GRADE_MAX_TOKENS,
    MAX_LESSON_CHARS,
    grade_blocks,
    grade_schema,
    grade_system,
    suggested_rating,
    unsafe_reply_text,
)
from learn_backend.llm.schema import check_schema, validate

VALID = {"score": 2, "missing_points": ["Price is per token"], "feedback": "Mostly right."}


@pytest.mark.parametrize(("score", "rating"), [(0, 1), (1, 2), (2, 3), (3, 4)])
def test_fr24_score_maps_to_a_suggested_rating(score: int, rating: int) -> None:
    assert suggested_rating(score) == rating


@pytest.mark.parametrize("score", [-1, 4, True])
def test_fr24_out_of_range_scores_have_no_rating(score: int) -> None:
    with pytest.raises(ValueError):
        suggested_rating(score)


def test_fr24_the_grade_schema_is_strict() -> None:
    schema = grade_schema()
    check_schema(schema)

    assert validate(VALID, schema) == []
    assert validate({**VALID, "missing_points": []}, schema) == []
    assert GRADE_MAX_TOKENS == 800


@pytest.mark.parametrize(
    "reply",
    [
        {"score": 2, "missing_points": []},
        {**VALID, "score": 4},
        {**VALID, "score": -1},
        {**VALID, "score": "2"},
        {**VALID, "rating": 4},
        {**VALID, "feedback": ""},
        {**VALID, "feedback": "x" * 601},
        {**VALID, "missing_points": ["a"] * 6},
        {**VALID, "missing_points": ["x" * 201]},
        {**VALID, "missing_points": [""]},
    ],
)
def test_fr24_invalid_grade_replies(reply: dict) -> None:
    assert validate(reply, grade_schema()) != []


def test_fr24_blocks_in_order_with_the_reference_answer_and_explanation() -> None:
    blocks = grade_blocks("Tokens", "B", "Explain.", "Key; points.", "See lesson 1.", "Mine.")

    assert [(b.name, b.text) for b in blocks] == [
        ("lesson_title", "Tokens"),
        ("lesson_text", "B"),
        ("card_prompt", "Explain."),
        ("reference_answer", "Key; points.\n\nSee lesson 1."),
        ("learner_answer", "Mine."),
    ]


def test_fr24_long_lessons_are_cut_missing_bodies_are_empty() -> None:
    long = grade_blocks("T", "x" * 30_000, "P", "A", None, "L")
    empty = grade_blocks("T", None, "P", "A", None, "L")

    assert long[1].text == "x" * MAX_LESSON_CHARS
    assert empty[1].text == ""
    assert empty[3].text == "A"


def test_sec01_the_grading_system_prompt_holds_only_instructions() -> None:
    system = grade_system()

    assert "learner_answer" in system
    assert "<<<DATA" in system  # describes the blocks, holds no data
    for word in ("score", "missing_points", "feedback"):
        assert word in system


@pytest.mark.parametrize(
    "bad",
    ["a\x00b", "a\x07b", "a\rb", "a\x1bb", "a\x7fb", "a\u202eb", "a\u2066b", "a\u2069b"],
)
def test_sec01_control_characters_in_a_reply_are_unsafe(bad: str) -> None:
    assert unsafe_reply_text({**VALID, "feedback": bad})
    assert unsafe_reply_text({**VALID, "missing_points": ["ok", bad]})


def test_sec01_tabs_newlines_and_plain_unicode_are_safe() -> None:
    reply = {**VALID, "feedback": "Line one.\n\tLine two: Lietuvių kalba, \u2028 ok"}

    assert not unsafe_reply_text(reply)
    assert not unsafe_reply_text(VALID)
