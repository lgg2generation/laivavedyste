"""FR-02: POST /reviews schedules a card with FSRS from the client's review time."""

import uuid
from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from learn_backend.api import reviews as reviews_api
from learn_backend.models import Review

NOW = datetime(2026, 12, 1, 12, 0, tzinfo=UTC)


@pytest.fixture(autouse=True)
def _now(set_now: Callable[[datetime], None]) -> None:
    set_now(NOW)


def _lesson(client: TestClient, status: str | None = None) -> str:
    topic = client.post("/topics", json={"slug": "phase-1", "name": "Phase 1", "kind": "phase"})
    assert topic.status_code == 201, topic.text
    lesson = client.post(
        "/lessons",
        json={"topic_id": topic.json()["id"], "type": "text", "title": "RAG", "body_md": "RAG"},
    )
    assert lesson.status_code == 201, lesson.text
    if status is not None:
        patched = client.patch(f"/lessons/{lesson.json()['id']}", json={"status": status})
        assert patched.status_code == 200, patched.text
    return lesson.json()["id"]


def _card(client: TestClient, lesson_id: str) -> dict[str, Any]:
    response = client.post(
        "/cards",
        json={"lesson_id": lesson_id, "type": "recall", "prompt": "RAG?", "answer": "Retrieval"},
    )
    assert response.status_code == 201, response.text
    return response.json()


@pytest.fixture
def lesson_id(client: TestClient) -> str:
    return _lesson(client)


@pytest.fixture
def card(client: TestClient, lesson_id: str) -> dict[str, Any]:
    return _card(client, lesson_id)


def _body(card_id: str, **fields: Any) -> dict[str, Any]:
    return {
        "id": str(uuid.uuid4()),
        "card_id": card_id,
        "rating": 3,
        "reviewed_at": "2026-12-01T06:00:00Z",
        "duration_ms": 4200,
        "answer_mode": "typed",
        "answer_text": "Retrieval-augmented generation",
        **fields,
    }


def _post(client: TestClient, body: dict[str, Any], expected: int = 201) -> dict[str, Any]:
    response = client.post("/reviews", json=body)
    assert response.status_code == expected, response.text
    return response.json()


def _at(value: str) -> datetime:
    return datetime.fromisoformat(value)


def _review_count(db_session: Session, review_id: str | None = None) -> int:
    query = select(func.count()).select_from(Review)
    if review_id is not None:
        query = query.where(Review.id == uuid.UUID(review_id))
    return db_session.scalar(query) or 0


def _stored(db_session: Session, review_id: str) -> Review:
    db_session.expire_all()
    review = db_session.get(Review, uuid.UUID(review_id))
    assert review is not None
    return review


def _error_fields(response: Any) -> set[str]:
    return {str(part) for error in response.json()["detail"] for part in error["loc"]}


def test_fr02_new_card_rated_good_enters_learning(client: TestClient, card: dict[str, Any]) -> None:
    result = _post(client, _body(card["id"], rating=3, reviewed_at="2026-12-01T08:00:00+02:00"))

    scheduled = result["card"]
    assert (scheduled["state"], scheduled["step"]) == ("learning", 1)
    assert (scheduled["reps"], scheduled["lapses"]) == (1, 0)
    assert scheduled["stability"] == pytest.approx(2.3065, abs=1e-9)
    assert scheduled["difficulty"] == pytest.approx(2.1181, abs=1e-4)
    assert _at(scheduled["last_review"]) == datetime(2026, 12, 1, 6, 0, tzinfo=UTC)
    assert _at(scheduled["due"]) == datetime(2026, 12, 1, 6, 10, tzinfo=UTC)
    fetched = client.get(f"/cards/{card['id']}").json()
    for field in ("state", "step", "stability", "difficulty", "reps", "lapses"):
        assert fetched[field] == scheduled[field], field
    for field in ("due", "last_review"):
        assert _at(fetched[field]) == _at(scheduled[field]), field


def test_fr02_new_card_rated_easy_graduates(client: TestClient, card: dict[str, Any]) -> None:
    scheduled = _post(client, _body(card["id"], rating=4))["card"]

    assert (scheduled["state"], scheduled["step"]) == ("review", None)
    assert scheduled["stability"] == pytest.approx(8.2956, abs=1e-9)
    assert scheduled["difficulty"] == pytest.approx(1.0, abs=1e-9)
    assert _at(scheduled["due"]) == datetime(2026, 12, 9, 6, 0, tzinfo=UTC)


def test_fr02_review_time_comes_from_the_client(
    client: TestClient, card: dict[str, Any], db_session: Session
) -> None:
    reviewed_at = NOW - timedelta(days=3)
    body = _body(card["id"], reviewed_at=reviewed_at.isoformat())

    result = _post(client, body)

    assert _at(result["card"]["last_review"]) == reviewed_at
    assert _at(result["card"]["due"]) == reviewed_at + timedelta(minutes=10)
    assert _stored(db_session, body["id"]).reviewed_at == reviewed_at


def test_fr02_fast_answers_are_scheduled_but_flagged(
    client: TestClient, lesson_id: str, db_session: Session
) -> None:
    fast, counted = _card(client, lesson_id), _card(client, lesson_id)
    fast_body = _body(fast["id"], duration_ms=2999)
    counted_body = _body(counted["id"], duration_ms=3000)

    fast_result = _post(client, fast_body)
    counted_result = _post(client, counted_body)

    assert (fast_result["card"]["reps"], counted_result["card"]["reps"]) == (1, 1)
    assert (fast_result["review"]["too_fast"], counted_result["review"]["too_fast"]) == (
        True,
        False,
    )
    assert _stored(db_session, fast_body["id"]).too_fast is True
    assert _stored(db_session, counted_body["id"]).too_fast is False


def test_fr02_replaying_a_review_is_harmless(
    client: TestClient, card: dict[str, Any], db_session: Session
) -> None:
    body = _body(card["id"])

    first = _post(client, body, 201)
    second = _post(client, body, 200)

    assert second["review"] == first["review"]
    fetched = client.get(f"/cards/{card['id']}").json()
    assert fetched["reps"] == 1
    assert _at(fetched["due"]) == _at(first["card"]["due"])
    assert _review_count(db_session, body["id"]) == 1


def test_fr02_replay_with_another_offset_is_the_same_review(
    client: TestClient, card: dict[str, Any]
) -> None:
    body = _body(card["id"])
    _post(client, body, 201)

    _post(client, {**body, "reviewed_at": "2026-12-01T08:00:00+02:00"}, 200)


def test_fr02_reusing_a_review_id_with_different_content(
    client: TestClient, card: dict[str, Any], db_session: Session
) -> None:
    body = _body(card["id"], rating=3)
    first = _post(client, body)

    response = client.post("/reviews", json={**body, "rating": 1})

    assert response.status_code == 409
    assert response.json() == {"detail": {"code": "id_conflict"}}
    assert _stored(db_session, body["id"]).rating == 3
    assert client.get(f"/cards/{card['id']}").json() == first["card"]


def _reviewed_at_six(client: TestClient, card: dict[str, Any]) -> dict[str, Any]:
    return _post(client, _body(card["id"], reviewed_at="2026-12-01T06:00:00Z"))["card"]


def test_fr02_review_older_than_the_last_review_is_kept_as_history(
    client: TestClient, card: dict[str, Any], db_session: Session
) -> None:
    before = _reviewed_at_six(client, card)
    body = _body(card["id"], rating=1, reviewed_at="2026-11-30T06:00:00Z")

    result = _post(client, body, 201)

    assert result["review"]["applied"] is False
    assert result["card"] == before
    assert _stored(db_session, body["id"]).applied is False
    assert client.get(f"/cards/{card['id']}").json() == before


def test_fr02_review_at_the_same_time_as_the_last_review_is_applied(
    client: TestClient, card: dict[str, Any]
) -> None:
    before = _reviewed_at_six(client, card)

    result = _post(client, _body(card["id"], rating=3, reviewed_at="2026-12-01T06:00:00Z"))

    assert result["review"]["applied"] is True
    assert result["card"]["reps"] == before["reps"] + 1


def test_fr02_fast_history_review_is_flagged(
    client: TestClient, card: dict[str, Any], db_session: Session
) -> None:
    before = _reviewed_at_six(client, card)
    body = _body(card["id"], reviewed_at="2026-11-30T06:00:00Z", duration_ms=2999)

    result = _post(client, body)

    assert (result["review"]["applied"], result["review"]["too_fast"]) == (False, True)
    assert result["card"] == before
    stored = _stored(db_session, body["id"])
    assert (stored.applied, stored.too_fast) == (False, True)


def test_fr02_review_at_the_epoch_is_accepted(client: TestClient, card: dict[str, Any]) -> None:
    _post(client, _body(card["id"], reviewed_at="2020-01-01T00:00:00Z"))


def test_fr02_replaying_a_history_only_review(
    client: TestClient, card: dict[str, Any], db_session: Session
) -> None:
    _reviewed_at_six(client, card)
    body = _body(card["id"], rating=1, reviewed_at="2026-11-30T06:00:00Z")
    _post(client, body, 201)

    replay = _post(client, body, 200)

    assert replay["review"]["applied"] is False
    assert _review_count(db_session, body["id"]) == 1


def test_fr02_applied_reviews_are_marked(
    client: TestClient, card: dict[str, Any], db_session: Session
) -> None:
    body = _body(card["id"], reviewed_at=NOW.isoformat())

    result = _post(client, body)

    assert result["review"]["applied"] is True
    assert _stored(db_session, body["id"]).applied is True


@pytest.mark.parametrize("status", ["archived", "inbox"])
def test_fr02_review_of_a_card_in_an_archived_lesson(client: TestClient, status: str) -> None:
    card = _card(client, _lesson(client, None if status == "inbox" else status))

    result = _post(client, _body(card["id"], rating=3))

    assert result["review"]["applied"] is True
    assert result["card"]["reps"] == 1


@pytest.mark.parametrize(
    ("change", "field"),
    [
        ({"rating": 0}, "rating"),
        ({"rating": 5}, "rating"),
        ({"duration_ms": -1}, "duration_ms"),
        ({"answer_mode": "telepathy"}, "answer_mode"),
        ({"reviewed_at": "2026-12-01T06:00:00"}, "reviewed_at"),
        ({"reviewed_at": (NOW + timedelta(minutes=5, seconds=1)).isoformat()}, "reviewed_at"),
        ({"reviewed_at": "2019-12-31T23:59:59Z"}, "reviewed_at"),
        ({"reviewed_at": "0001-01-01T00:00:00Z"}, "reviewed_at"),
        ({"answer_text": "Retrieval\u0000augmented"}, "answer_text"),
        ({"id": "not-a-uuid"}, "id"),
        ({"stability": 3}, "stability"),
    ],
)
def test_fr02_invalid_review(
    client: TestClient,
    card: dict[str, Any],
    db_session: Session,
    change: dict[str, Any],
    field: str,
) -> None:
    response = client.post("/reviews", json=_body(card["id"], **change))

    assert response.status_code == 422, response.text
    assert field in _error_fields(response)
    assert _review_count(db_session) == 0
    assert client.get(f"/cards/{card['id']}").json() == card


def test_fr02_review_up_to_five_minutes_ahead_is_accepted(
    client: TestClient, card: dict[str, Any]
) -> None:
    _post(client, _body(card["id"], reviewed_at=(NOW + timedelta(minutes=5)).isoformat()))


def test_fr02_review_for_an_unknown_card(client: TestClient, db_session: Session) -> None:
    response = client.post("/reviews", json=_body(str(uuid.uuid4())))

    assert response.status_code == 422
    assert "card_id" in _error_fields(response)
    assert _review_count(db_session) == 0


def test_fr02_reviews_need_a_token(
    anon_client: TestClient, card: dict[str, Any], db_session: Session
) -> None:
    response = anon_client.post("/reviews", json=_body(card["id"]))

    assert response.status_code == 401
    assert _review_count(db_session) == 0


def test_fr02_concurrent_insert_of_the_same_id_is_retried_as_a_replay(
    client: TestClient,
    card: dict[str, Any],
    db_session: Session,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # Another request stored this id after our lookup but before our commit:
    # the row exists, but the first lookup does not see it.
    body = _body(card["id"])
    db_session.add(
        Review(
            id=uuid.UUID(body["id"]),
            card_id=uuid.UUID(card["id"]),
            rating=body["rating"],
            reviewed_at=_at(body["reviewed_at"]),
            duration_ms=body["duration_ms"],
            answer_mode=body["answer_mode"],
            answer_text=body["answer_text"],
        )
    )
    db_session.commit()
    real_find = reviews_api._find_review
    calls: list[uuid.UUID] = []

    def find_after_race(session: Session, review_id: uuid.UUID) -> Review | None:
        calls.append(review_id)
        return None if len(calls) == 1 else real_find(session, review_id)

    monkeypatch.setattr(reviews_api, "_find_review", find_after_race)

    result = _post(client, body, 200)

    assert len(calls) == 2
    assert result["review"]["id"] == body["id"]
    assert result["card"]["reps"] == 0
    assert _review_count(db_session, body["id"]) == 1
