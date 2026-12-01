"""FR-24: POST /grades, GET /grades/{review_id} and late grading through POST /reviews."""

import uuid
from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from learn_backend.grading.run import grade_once
from learn_backend.llm import Usage
from learn_backend.llm.fake import FakeProvider, FakeReply
from learn_backend.llm.settings import LlmSettings
from learn_backend.models import AnswerMode, Card, Grade
from learn_backend.scheduler import FsrsCard, review_card
from learn_backend.worker.settings import GraderSettings

NOW = datetime(2026, 12, 1, 10, 0, tzinfo=UTC)
PROMPT = "Explain why Lithuanian text costs more tokens."
ANSWER = "Tokenizers favour English; Lithuanian splits into more tokens; price is per token."
OUT_FIELDS = {
    "review_id",
    "card_id",
    "status",
    "score",
    "suggested_rating",
    "missing_points",
    "feedback",
    "error",
}
SETTINGS = GraderSettings(
    database_url="unused",
    llm=LlmSettings(provider="claude", api_key="unused", model_grade="fake-grade-model"),
)


@pytest.fixture(autouse=True)
def _now(set_now: Callable[[datetime], None]) -> None:
    set_now(NOW)


def _create(client: TestClient, path: str, body: dict[str, Any]) -> str:
    response = client.post(path, json=body)
    assert response.status_code == 201, response.text
    return response.json()["id"]


@pytest.fixture
def lesson_id(client: TestClient) -> str:
    topic = _create(client, "/topics", {"slug": "phase-1", "name": "Phase 1", "kind": "phase"})
    return _create(
        client,
        "/lessons",
        {"topic_id": topic, "type": "text", "title": "Tokens", "body_md": "B", "status": "active"},
    )


@pytest.fixture
def card_e(client: TestClient, lesson_id: str) -> str:
    return _create(
        client,
        "/cards",
        {
            "lesson_id": lesson_id,
            "type": "explain_back",
            "prompt": PROMPT,
            "answer": ANSWER,
            "explanation": "See lesson 1.",
        },
    )


@pytest.fixture
def recall_card(client: TestClient, lesson_id: str) -> str:
    return _create(
        client,
        "/cards",
        {"lesson_id": lesson_id, "type": "recall", "prompt": "Q?", "answer": "A"},
    )


def _body(card_id: str, review_id: str | None = None, **fields: Any) -> dict[str, Any]:
    body = {
        "review_id": review_id or str(uuid.uuid4()),
        "card_id": card_id,
        "answer_text": "Lithuanian splits into more tokens.",
        "answer_mode": "spoken",
    }
    body.update(fields)
    return body


def _review(card_id: str, review_id: str | None = None, **fields: Any) -> dict[str, Any]:
    body = {
        "id": review_id or str(uuid.uuid4()),
        "card_id": card_id,
        "rating": 3,
        "reviewed_at": (NOW - timedelta(hours=1)).isoformat(),
        "duration_ms": 20_000,
    }
    body.update(fields)
    return body


def _grades(db_session: Session) -> list[Grade]:
    db_session.expire_all()
    return list(db_session.scalars(select(Grade)))


def _grade_count(db_session: Session) -> int:
    return db_session.scalar(select(func.count()).select_from(Grade)) or 0


def _error_fields(response: Any) -> set[str]:
    return {str(error["loc"][-1]) for error in response.json()["detail"]}


def _add(db_session: Session, card_id: str, **fields: Any) -> Grade:
    values: dict[str, Any] = {
        "review_id": uuid.uuid4(),
        "card_id": uuid.UUID(card_id),
        "answer_text": "x",
        "source": "live",
        "answer_mode": AnswerMode.typed,
        "status": "pending",
    }
    values.update(fields)
    grade = Grade(**values)
    db_session.add(grade)
    db_session.commit()
    return grade


def test_fr24_request_a_grade(client: TestClient, card_e: str, db_session: Session) -> None:
    review_id = str(uuid.uuid4())

    posted = client.post("/grades", json=_body(card_e, review_id))
    fetched = client.get(f"/grades/{review_id}")

    assert posted.status_code == 202, posted.text
    assert fetched.status_code == 200
    for body in (posted.json(), fetched.json()):
        assert set(body) == OUT_FIELDS
        assert (body["review_id"], body["card_id"], body["status"]) == (
            review_id,
            card_e,
            "pending",
        )
        for field in ("score", "suggested_rating", "missing_points", "feedback", "error"):
            assert body[field] is None
    [grade] = _grades(db_session)
    assert (grade.answer_text, grade.answer_mode, grade.source) == (
        "Lithuanian splits into more tokens.",
        AnswerMode.spoken,
        "live",
    )


def test_fr24_only_explain_cards_are_graded(
    client: TestClient, recall_card: str, db_session: Session
) -> None:
    for card_id in (recall_card, str(uuid.uuid4())):
        response = client.post("/grades", json=_body(card_id))
        assert response.status_code == 422
        assert "card_id" in _error_fields(response)
    assert _grade_count(db_session) == 0


@pytest.mark.parametrize(
    ("change", "field"),
    [
        ({"answer_text": ""}, "answer_text"),
        ({"answer_text": "   "}, "answer_text"),
        ({"answer_text": "a" * 4001}, "answer_text"),
        ({"answer_text": "a\x00b"}, "answer_text"),
        ({"answer_mode": "choice"}, "answer_mode"),
        ({"review_id": "not-a-uuid"}, "review_id"),
        ({"score": 3}, "score"),
    ],
)
def test_fr24_invalid_grade_requests(
    client: TestClient, card_e: str, db_session: Session, change: dict, field: str
) -> None:
    response = client.post("/grades", json=_body(card_e, **change))

    assert response.status_code == 422
    assert field in _error_fields(response)
    assert _grade_count(db_session) == 0


def test_fr24_an_answer_of_4000_code_points_is_accepted(client: TestClient, card_e: str) -> None:
    response = client.post("/grades", json=_body(card_e, answer_text="a" * 4000))

    assert response.status_code == 202


def test_fr24_replaying_a_grade_request(
    client: TestClient, card_e: str, db_session: Session
) -> None:
    body = _body(card_e)

    first = client.post("/grades", json=body)
    second = client.post("/grades", json=body)
    third = client.post("/grades", json={**body, "answer_text": "Something else."})

    assert first.status_code == 202
    assert second.status_code == 200
    assert second.json() == first.json()
    assert third.status_code == 409
    assert third.json() == {"detail": {"code": "id_conflict"}}
    [grade] = _grades(db_session)
    assert grade.answer_text == body["answer_text"]


def test_fr24_unknown_grade_and_missing_token(
    client: TestClient, anon_client: TestClient, card_e: str, db_session: Session
) -> None:
    body = _body(card_e)

    assert client.get(f"/grades/{uuid.uuid4()}").status_code == 404
    assert anon_client.post("/grades", json=body).status_code == 401
    assert anon_client.get(f"/grades/{body['review_id']}").status_code == 401
    assert _grade_count(db_session) == 0


def test_fr24_the_queue_is_bounded(client: TestClient, card_e: str, db_session: Session) -> None:
    for _ in range(19):
        _add(db_session, card_e)
    grading = _add(db_session, card_e, status="grading", claimed_at=NOW)

    refused = client.post("/grades", json=_body(card_e))

    assert refused.status_code == 429
    assert refused.json() == {"detail": {"code": "grade_queue_full"}}
    assert _grade_count(db_session) == 20

    grading.status = "done"
    grading.score = 2
    grading.missing_points = []
    grading.feedback = "ok"
    db_session.commit()

    assert client.post("/grades", json=_body(card_e)).status_code == 202


def test_fr24_late_grades_do_not_fill_the_queue(
    client: TestClient, card_e: str, db_session: Session
) -> None:
    for _ in range(30):
        _add(db_session, card_e, source="late")

    assert client.post("/grades", json=_body(card_e)).status_code == 202


def test_fr24_answer_length_counts_code_points(
    client: TestClient, card_e: str, db_session: Session
) -> None:
    live_text = "a" * 3999 + "\U0001f600"
    live = client.post("/grades", json=_body(card_e, answer_text=live_text))
    review_id = str(uuid.uuid4())
    late_text = "a" * 3999 + "\U0001f600" + "b"
    stored = client.post(
        "/reviews",
        json=_review(card_e, review_id, answer_mode="typed", answer_text=late_text),
    )

    assert live.status_code == 202, live.text
    assert stored.status_code == 201, stored.text
    by_source = {grade.source: grade for grade in _grades(db_session)}
    assert by_source["live"].answer_text == live_text
    assert by_source["late"].answer_text == "a" * 3999 + "\U0001f600"
    assert str(by_source["late"].review_id) == review_id


def test_fr24_answers_recorded_offline_are_graded_later(
    client: TestClient, card_e: str, db_session: Session
) -> None:
    review_id = str(uuid.uuid4())

    response = client.post(
        "/reviews",
        json=_review(
            card_e, review_id, answer_mode="spoken", answer_text="Lithuanian needs more tokens."
        ),
    )

    assert response.status_code == 201, response.text
    [grade] = _grades(db_session)
    assert (str(grade.review_id), str(grade.card_id), grade.status, grade.source) == (
        review_id,
        card_e,
        "pending",
        "late",
    )
    assert (grade.answer_text, grade.answer_mode) == (
        "Lithuanian needs more tokens.",
        AnswerMode.spoken,
    )


def test_fr24_reviews_that_get_no_late_grade(
    client: TestClient, card_e: str, recall_card: str, db_session: Session
) -> None:
    existing = _add(db_session, card_e, answer_text="Live text.")
    bodies = [
        _review(card_e, str(existing.review_id), answer_mode="spoken", answer_text="Other."),
        _review(recall_card, answer_mode="typed", answer_text="A"),
        _review(card_e, answer_mode="typed", answer_text="   "),
        _review(card_e),
        _review(
            card_e,
            answer_mode="typed",
            answer_text="Old answer.",
            reviewed_at=(NOW - timedelta(days=8)).isoformat(),
        ),
    ]

    for body in bodies:
        response = client.post("/reviews", json=body)
        assert response.status_code == 201, response.text

    [grade] = _grades(db_session)
    assert (grade.review_id, grade.answer_text) == (existing.review_id, "Live text.")


def test_fr24_a_grade_never_changes_the_schedule(
    client: TestClient, card_e: str, db_session: Session
) -> None:
    grade = _add(
        db_session, card_e, status="done", score=0, missing_points=["all"], feedback="Wrong."
    )
    card = db_session.get(Card, uuid.UUID(card_e))
    assert card is not None
    before = FsrsCard(
        state=card.state.value,
        step=card.step,
        stability=card.stability,
        difficulty=card.difficulty,
        due=card.due,
        last_review=card.last_review,
        reps=card.reps,
        lapses=card.lapses,
    )
    at = datetime(2026, 12, 1, 9, 59, tzinfo=UTC)

    response = client.post(
        "/reviews",
        json=_review(
            card_e,
            str(grade.review_id),
            rating=3,
            reviewed_at=at.isoformat(),
            answer_mode="spoken",
            answer_text="Mine.",
        ),
    )

    assert response.status_code == 201, response.text
    body = response.json()
    assert body["review"]["rating"] == 3
    expected = review_card(before, 3, at)
    returned = body["card"]
    assert returned["state"] == expected.state
    assert returned["step"] == expected.step
    assert returned["reps"] == expected.reps
    assert returned["lapses"] == expected.lapses
    assert returned["stability"] == pytest.approx(expected.stability)
    assert returned["difficulty"] == pytest.approx(expected.difficulty)
    assert datetime.fromisoformat(returned["due"]) == expected.due
    [stored] = _grades(db_session)
    assert (stored.status, stored.score, stored.answer_text) == ("done", 0, "x")


def test_fr24_deleting_a_card_deletes_its_grades(
    client: TestClient, card_e: str, db_session: Session
) -> None:
    _add(db_session, card_e)

    assert client.delete(f"/cards/{card_e}").status_code == 204
    assert _grade_count(db_session) == 0


def test_fr24_get_shows_a_finished_grade(
    client: TestClient, card_e: str, db_session: Session
) -> None:
    grade = _add(db_session, card_e, created_at=NOW)
    reply = {"score": 2, "missing_points": ["Price is per token"], "feedback": "Mostly right."}

    grade_once(db_session, FakeProvider([FakeReply(reply, Usage(1500, 120))]), SETTINGS, NOW)
    body = client.get(f"/grades/{grade.review_id}").json()

    assert body == {
        "review_id": str(grade.review_id),
        "card_id": card_e,
        "status": "done",
        "score": 2,
        "suggested_rating": 3,
        "missing_points": ["Price is per token"],
        "feedback": "Mostly right.",
        "error": None,
    }


def test_sec01_a_grade_reply_cannot_carry_a_rating(
    client: TestClient, card_e: str, db_session: Session
) -> None:
    grade = _add(db_session, card_e, created_at=NOW)
    reply = {"score": 3, "missing_points": [], "feedback": "ok", "rating": 4}

    grade_once(db_session, FakeProvider([reply]), SETTINGS, NOW)
    body = client.get(f"/grades/{grade.review_id}").json()

    assert (body["status"], body["error"]) == ("failed", "invalid_output")
    assert (body["score"], body["suggested_rating"]) == (None, None)


@pytest.mark.parametrize("mode", [None, "choice", "typed"])
def test_fr24_late_grades_of_other_modes_are_typed(
    client: TestClient, card_e: str, db_session: Session, mode: str | None
) -> None:
    body = _review(card_e, answer_text="Lithuanian needs more tokens.")
    if mode is not None:
        body["answer_mode"] = mode

    assert client.post("/reviews", json=body).status_code == 201

    [grade] = _grades(db_session)
    assert (grade.source, grade.answer_mode) == ("late", AnswerMode.typed)


@pytest.mark.parametrize(
    ("age", "graded"), [(timedelta(days=7), True), (timedelta(days=7, seconds=1), False)]
)
def test_fr24_the_late_grading_window_is_seven_days(
    client: TestClient, card_e: str, db_session: Session, age: timedelta, graded: bool
) -> None:
    body = _review(
        card_e,
        answer_mode="typed",
        answer_text="Old answer.",
        reviewed_at=(NOW - age).isoformat(),
    )

    assert client.post("/reviews", json=body).status_code == 201

    assert _grade_count(db_session) == (1 if graded else 0)


def test_fr24_an_answer_blank_in_its_first_4000_code_points_gets_no_late_grade(
    client: TestClient, card_e: str, db_session: Session
) -> None:
    body = _review(card_e, answer_mode="typed", answer_text=" " * 4000 + "late words")

    assert client.post("/reviews", json=body).status_code == 201

    assert _grade_count(db_session) == 0
