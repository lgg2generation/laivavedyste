"""FR-19: GET /reviews?since=&limit= lists review rows for the app's sync."""

import uuid
from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import update
from sqlalchemy.orm import Session

from learn_backend.models import Review

NOW = datetime(2026, 12, 1, 12, 0, tzinfo=UTC)
REVIEW_FIELDS = {
    "id",
    "card_id",
    "rating",
    "reviewed_at",
    "duration_ms",
    "answer_mode",
    "answer_text",
    "created_at",
    "applied",
    "too_fast",
}


@pytest.fixture(autouse=True)
def _now(set_now: Callable[[datetime], None]) -> None:
    set_now(NOW)


def _card(client: TestClient) -> str:
    topic = client.post("/topics", json={"slug": "phase-1", "name": "Phase 1", "kind": "phase"})
    assert topic.status_code == 201, topic.text
    lesson = client.post(
        "/lessons",
        json={"topic_id": topic.json()["id"], "type": "text", "title": "RAG", "body_md": "RAG"},
    )
    assert lesson.status_code == 201, lesson.text
    card = client.post(
        "/cards",
        json={
            "lesson_id": lesson.json()["id"],
            "type": "recall",
            "prompt": "RAG?",
            "answer": "Retrieval",
        },
    )
    assert card.status_code == 201, card.text
    return card.json()["id"]


def _review(client: TestClient, card_id: str, reviewed_at: str) -> str:
    body: dict[str, Any] = {
        "id": str(uuid.uuid4()),
        "card_id": card_id,
        "rating": 3,
        "reviewed_at": reviewed_at,
        "duration_ms": 4200,
        "answer_mode": "typed",
        "answer_text": "Retrieval",
    }
    response = client.post("/reviews", json=body)
    assert response.status_code == 201, response.text
    return body["id"]


@pytest.fixture
def three_reviews(client: TestClient, db_session: Session) -> list[tuple[str, datetime]]:
    """Three reviews created through POST /reviews; the test transaction gives them one
    `now()`, so their `created_at` is moved to three different times afterwards."""
    card_id = _card(client)
    rows = []
    base = datetime(2026, 12, 1, 6, 0, tzinfo=UTC)
    for i in range(3):
        review_id = _review(client, card_id, f"2026-12-01T0{6 + i}:00:00Z")
        created = base + timedelta(hours=i, microseconds=123456)
        db_session.execute(
            update(Review).where(Review.id == uuid.UUID(review_id)).values(created_at=created)
        )
        rows.append((review_id, created))
    db_session.commit()
    return rows


def _list(client: TestClient, **params: str) -> list[dict[str, Any]]:
    response = client.get("/reviews", params=params)
    assert response.status_code == 200, response.text
    return response.json()


def test_fr19_backend_lists_reviews_since_a_time(
    client: TestClient, three_reviews: list[tuple[str, datetime]]
) -> None:
    ids = [review_id for review_id, _ in three_reviews]

    everything = _list(client)
    since_second = _list(client, since=three_reviews[1][1].isoformat())
    first_only = _list(client, limit="1")

    assert [row["id"] for row in everything] == ids
    assert [row["id"] for row in since_second] == ids[1:]
    assert [row["id"] for row in first_only] == ids[:1]
    for row in everything:
        assert set(row) == REVIEW_FIELDS
    assert datetime.fromisoformat(everything[1]["created_at"]) == three_reviews[1][1]


def test_fr19_equal_created_at_is_ordered_by_id(client: TestClient, db_session: Session) -> None:
    card_id = _card(client)
    ids = [_review(client, card_id, f"2026-12-01T0{6 + i}:00:00Z") for i in range(3)]
    same = datetime(2026, 12, 1, 9, 0, tzinfo=UTC)
    db_session.execute(update(Review).values(created_at=same))
    db_session.commit()

    rows = _list(client)

    assert [row["id"] for row in rows] == sorted(ids, key=lambda value: uuid.UUID(value).bytes)


@pytest.mark.parametrize(
    ("params", "field"),
    [
        ({"since": "2026-12-01T06:00:00"}, "since"),
        ({"limit": "0"}, "limit"),
        ({"limit": "1001"}, "limit"),
    ],
)
def test_fr19_invalid_review_listing(
    client: TestClient, params: dict[str, str], field: str
) -> None:
    response = client.get("/reviews", params=params)

    assert response.status_code == 422, response.text
    assert any(error["loc"][-1] == field for error in response.json()["detail"])


def test_fr19_review_listing_needs_a_token(anon_client: TestClient) -> None:
    response = anon_client.get("/reviews")

    assert response.status_code == 401
