"""FR-04: per-type card rules (stdlib)."""

import pytest

from learn_backend.content_rules import SUPPORTED_CARD_TYPES, card_errors


def _fields(errors: list[tuple[str, str]]) -> set[str]:
    return {field for field, _ in errors}


RECALL = {"type": "recall", "prompt": "What does RAG stand for?", "answer": "Retrieval-augmented"}
MCQ = {
    "type": "multiple_choice",
    "prompt": "Which transport does a local MCP server use?",
    "options": ["stdio", "HTTP+SSE", "gRPC"],
    "answer": "stdio",
}


def test_fr04_supported_card_types() -> None:
    assert frozenset({"recall", "multiple_choice"}) == SUPPORTED_CARD_TYPES


def test_fr04_valid_cards() -> None:
    assert card_errors(RECALL) == []
    assert card_errors({**RECALL, "options": None, "explanation": "See lesson 3"}) == []
    assert card_errors(MCQ) == []


@pytest.mark.parametrize(
    ("change", "field"),
    [
        ({"answer": ""}, "answer"),
        ({"answer": None}, "answer"),
        ({"answer": "  "}, "answer"),
        ({"prompt": ""}, "prompt"),
        ({"options": ["a", "b"]}, "options"),
        ({"options": []}, "options"),
    ],
)
def test_fr04_recall_card_shape_errors(change: dict, field: str) -> None:
    assert _fields(card_errors({**RECALL, **change})) == {field}


@pytest.mark.parametrize(
    ("change", "field"),
    [
        ({"options": ["stdio"]}, "options"),
        ({"options": [f"o{i}" for i in range(7)], "answer": "o0"}, "options"),
        ({"options": ["stdio", "stdio", "gRPC"]}, "options"),
        ({"options": ["stdio", "", "gRPC"]}, "options"),
        ({"options": ["stdio", 3, "gRPC"]}, "options"),
        ({"options": "stdio,gRPC"}, "options"),
        ({"options": None}, "options"),
        ({"answer": "WebSocket"}, "answer"),
        ({"answer": ""}, "answer"),
    ],
)
def test_fr04_invalid_multiple_choice_card(change: dict, field: str) -> None:
    assert field in _fields(card_errors({**MCQ, **change}))


def test_fr04_six_options_are_allowed() -> None:
    assert card_errors({**MCQ, "options": [f"o{i}" for i in range(6)], "answer": "o5"}) == []


@pytest.mark.parametrize("card_type", ["explain_back", "code", "image_occlusion", "podcast"])
def test_fr04_later_card_types_are_not_accepted_yet(card_type: str) -> None:
    assert _fields(card_errors({**RECALL, "type": card_type})) == {"type"}


def test_fr04_options_and_answer_compare_stripped() -> None:
    assert card_errors({**MCQ, "options": [" stdio ", "gRPC"], "answer": "stdio"}) == []
    assert card_errors({**MCQ, "options": ["stdio", "gRPC"], "answer": " stdio\n"}) == []
    assert _fields(card_errors({**MCQ, "options": ["stdio", "stdio "], "answer": "stdio"})) == {
        "options"
    }
