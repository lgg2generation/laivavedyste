"""FR-04: recall and multiple-choice cards with read-only FSRS state."""

import uuid
from datetime import UTC, datetime, timedelta

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import func, select, text
from sqlalchemy.orm import Session

from learn_backend.models import Card, Review

FSRS_FIELDS = {
    "stability": 1.5,
    "difficulty": 5.0,
    "due": "2030-01-01T00:00:00Z",
    "state": "review",
    "step": 1,
    "reps": 3,
    "lapses": 1,
    "last_review": "2026-01-01T00:00:00Z",
}


def _card_count(db_session: Session) -> int:
    return db_session.scalar(select(func.count()).select_from(Card)) or 0


def _lesson(client: TestClient, slug: str = "phase-1") -> str:
    topic = client.post("/topics", json={"slug": slug, "name": slug, "kind": "phase"})
    assert topic.status_code == 201, topic.text
    lesson = client.post(
        "/lessons",
        json={"topic_id": topic.json()["id"], "type": "text", "title": "RAG", "body_md": "RAG"},
    )
    assert lesson.status_code == 201, lesson.text
    return lesson.json()["id"]


@pytest.fixture
def lesson_id(client: TestClient) -> str:
    return _lesson(client)


def _recall(lesson_id: str, **fields: object) -> dict:
    return {
        "lesson_id": lesson_id,
        "type": "recall",
        "prompt": "What does RAG stand for?",
        "answer": "Retrieval-augmented generation",
        **fields,
    }


def _mcq(lesson_id: str, **fields: object) -> dict:
    return {
        "lesson_id": lesson_id,
        "type": "multiple_choice",
        "prompt": "Which transport does a local MCP server use?",
        "options": ["stdio", "HTTP+SSE", "gRPC"],
        "answer": "stdio",
        **fields,
    }


def _create(client: TestClient, body: dict) -> dict:
    response = client.post("/cards", json=body)
    assert response.status_code == 201, response.text
    return response.json()


def _error_fields(response) -> set[str]:
    return {str(part) for error in response.json()["detail"] for part in error["loc"]}


def _options_is_sql_null(db_session: Session, card_id: str) -> bool:
    return bool(
        db_session.scalar(
            text("SELECT options IS NULL FROM cards WHERE id = :id"), {"id": uuid.UUID(card_id)}
        )
    )


def test_fr04_create_a_recall_card(client: TestClient, lesson_id: str, db_session: Session) -> None:
    response = client.post("/cards", json=_recall(lesson_id))

    assert response.status_code == 201
    body = response.json()
    uuid.UUID(body["id"])
    assert body["options"] is None
    assert (body["state"], body["step"], body["reps"], body["lapses"]) == ("new", None, 0, 0)
    assert (body["stability"], body["difficulty"], body["last_review"]) == (None, None, None)
    due = datetime.fromisoformat(body["due"])
    assert abs(due - datetime.now(UTC)) < timedelta(seconds=60)
    assert _options_is_sql_null(db_session, body["id"])


def test_fr04_recall_options_stay_sql_null(
    client: TestClient, lesson_id: str, db_session: Session
) -> None:
    card = _create(client, _recall(lesson_id, options=None))
    patched = client.patch(f"/cards/{card['id']}", json={"options": None, "answer": "RAG"})

    assert patched.status_code == 200, patched.text
    assert patched.json()["options"] is None
    assert _options_is_sql_null(db_session, card["id"])


def test_fr04_create_a_multiple_choice_card(client: TestClient, lesson_id: str) -> None:
    response = client.post("/cards", json=_mcq(lesson_id))

    assert response.status_code == 201
    assert response.json()["options"] == ["stdio", "HTTP+SSE", "gRPC"]


@pytest.mark.parametrize(
    "change",
    [
        {"options": ["stdio"]},
        {"options": [f"o{i}" for i in range(7)], "answer": "o0"},
        {"options": ["stdio", "stdio", "gRPC"]},
        {"answer": "WebSocket"},
    ],
)
def test_fr04_invalid_multiple_choice_card(
    client: TestClient, lesson_id: str, db_session: Session, change: dict
) -> None:
    response = client.post("/cards", json=_mcq(lesson_id, **change))

    assert response.status_code == 422
    assert _card_count(db_session) == 0


@pytest.mark.parametrize(
    ("change", "field"),
    [({"answer": ""}, "answer"), ({"prompt": ""}, "prompt"), ({"options": ["a", "b"]}, "options")],
)
def test_fr04_recall_card_shape_errors(
    client: TestClient, lesson_id: str, change: dict, field: str
) -> None:
    response = client.post("/cards", json=_recall(lesson_id, **change))

    assert response.status_code == 422
    assert field in _error_fields(response)


EXPLAIN_PROMPT = (
    "Explain why a Lithuanian paragraph costs more tokens than its English translation."
)
EXPLAIN_ANSWER = (
    "Tokenizers are trained mostly on English; less common languages split into more, "
    "shorter tokens; price is per token."
)


def _explain(lesson_id: str, **fields: object) -> dict:
    body = {
        "lesson_id": lesson_id,
        "type": "explain_back",
        "prompt": EXPLAIN_PROMPT,
        "answer": EXPLAIN_ANSWER,
    }
    body.update(fields)
    return body


def test_fr04_create_an_explain_back_card(client: TestClient, lesson_id: str) -> None:
    response = client.post("/cards", json=_explain(lesson_id))

    assert response.status_code == 201
    body = response.json()
    assert (body["type"], body["options"], body["state"]) == ("explain_back", None, "new")
    listed = client.get("/cards", params={"lesson_id": lesson_id}).json()
    assert body["id"] in {card["id"] for card in listed}


@pytest.mark.parametrize(
    ("change", "field"),
    [
        ({"answer": ""}, "answer"),
        ({"prompt": "   "}, "prompt"),
        ({"options": ["a", "b"]}, "options"),
    ],
)
def test_fr04_explain_back_card_shape_errors(
    client: TestClient, lesson_id: str, db_session: Session, change: dict, field: str
) -> None:
    response = client.post("/cards", json=_explain(lesson_id, **change))

    assert response.status_code == 422
    assert field in _error_fields(response)
    assert _card_count(db_session) == 0


@pytest.mark.parametrize("card_type", ["code", "image_occlusion"])
def test_fr04_later_card_types_are_not_accepted_yet(
    client: TestClient, lesson_id: str, db_session: Session, card_type: str
) -> None:
    response = client.post("/cards", json=_recall(lesson_id, type=card_type))

    assert response.status_code == 422
    assert _card_count(db_session) == 0


@pytest.mark.parametrize(("field", "value"), list(FSRS_FIELDS.items()))
def test_fr04_fsrs_fields_are_read_only(
    client: TestClient, lesson_id: str, db_session: Session, field: str, value: object
) -> None:
    assert client.post("/cards", json=_recall(lesson_id, **{field: value})).status_code == 422
    assert _card_count(db_session) == 0

    card = _create(client, _recall(lesson_id))
    response = client.patch(f"/cards/{card['id']}", json={field: value})

    assert response.status_code == 422
    fetched = client.get(f"/cards/{card['id']}").json()
    assert {k: fetched[k] for k in FSRS_FIELDS} == {k: card[k] for k in FSRS_FIELDS}


def test_fr04_card_for_an_unknown_lesson(
    client: TestClient, db_session: Session, lesson_id: str
) -> None:
    response = client.post("/cards", json=_recall(str(uuid.uuid4())))

    assert response.status_code == 422
    assert "lesson_id" in _error_fields(response)
    assert _card_count(db_session) == 0


def test_fr04_update_a_card(client: TestClient, lesson_id: str) -> None:
    card = _create(client, _recall(lesson_id))
    change = {"answer": "RAG = retrieval-augmented generation", "explanation": "See lesson 3"}

    response = client.patch(f"/cards/{card['id']}", json=change)

    assert response.status_code == 200
    fetched = client.get(f"/cards/{card['id']}").json()
    assert (fetched["answer"], fetched["explanation"]) == (change["answer"], "See lesson 3")
    assert (fetched["type"], fetched["prompt"]) == ("recall", card["prompt"])


def test_fr04_update_checks_the_merged_state(client: TestClient, lesson_id: str) -> None:
    card = _create(client, _mcq(lesson_id))

    response = client.patch(f"/cards/{card['id']}", json={"options": ["HTTP+SSE", "gRPC"]})

    assert response.status_code == 422
    assert "answer" in _error_fields(response)
    assert client.get(f"/cards/{card['id']}").json()["options"] == card["options"]


@pytest.mark.parametrize("change", [{"type": "multiple_choice"}, {"lesson_id": str(uuid.uuid4())}])
def test_fr04_card_type_is_immutable(client: TestClient, lesson_id: str, change: dict) -> None:
    card = _create(client, _recall(lesson_id))

    response = client.patch(f"/cards/{card['id']}", json=change)

    assert response.status_code == 422
    fetched = client.get(f"/cards/{card['id']}").json()
    assert (fetched["type"], fetched["lesson_id"]) == ("recall", lesson_id)


def test_fr04_list_cards_of_a_lesson(client: TestClient, lesson_id: str) -> None:
    other = _lesson(client, "phase-2")
    a_ids = {_create(client, _recall(lesson_id))["id"] for _ in range(3)}
    _create(client, _recall(other))

    response = client.get("/cards", params={"lesson_id": lesson_id})

    assert response.status_code == 200
    assert sorted(c["id"] for c in response.json()) == sorted(a_ids)


def test_fr04_delete_a_card(client: TestClient, lesson_id: str, db_session: Session) -> None:
    unreviewed = _create(client, _recall(lesson_id))
    reviewed = _create(client, _recall(lesson_id))
    db_session.add(
        Review(
            card_id=uuid.UUID(reviewed["id"]),
            rating=3,
            reviewed_at=datetime.now(UTC),
            duration_ms=4200,
        )
    )
    db_session.commit()

    assert client.delete(f"/cards/{unreviewed['id']}").status_code == 204
    assert client.get(f"/cards/{unreviewed['id']}").status_code == 404
    assert client.delete(f"/cards/{reviewed['id']}").status_code == 409
    assert client.get(f"/cards/{reviewed['id']}").status_code == 200


@pytest.mark.parametrize("method", ["GET", "PATCH", "DELETE"])
def test_fr04_unknown_card_id(client: TestClient, method: str) -> None:
    kwargs = {"json": {"prompt": "x"}} if method == "PATCH" else {}

    response = client.request(method, f"/cards/{uuid.uuid4()}", **kwargs)

    assert response.status_code == 404


@pytest.mark.parametrize("field", ["prompt", "answer", "explanation"])
def test_fr04_card_text_with_nul_is_rejected(
    client: TestClient, lesson_id: str, db_session: Session, field: str
) -> None:
    response = client.post("/cards", json=_recall(lesson_id, **{field: "RAG\u0000"}))

    assert response.status_code == 422
    assert field in _error_fields(response)
    assert _card_count(db_session) == 0
