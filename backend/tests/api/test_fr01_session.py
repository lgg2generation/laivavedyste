"""FR-01: GET /session/today builds the local day's session.

Review history is created through POST /reviews. A new card rated Easy graduates
to `review` due exactly 8 days later (FR-02 fixture), which is how cards get a
chosen `due`: `_review_card(due)` rates a new card Easy at `due - 8 days`.
"""

import uuid
from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from typing import Any

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from sqlalchemy import Connection
from sqlalchemy.orm import Session

from apihelpers import AUTH, app_env
from dbfixtures import session_override
from learn_backend.clock import get_now
from learn_backend.db import get_session
from learn_backend.main import create_app
from learn_backend.models import Card, Lesson

VILNIUS = "Europe/Vilnius"
# Local date 2026-12-01 in Vilnius: [2026-11-30T22:00Z, 2026-12-01T22:00Z).
NOW = datetime(2026, 12, 1, 10, 0, tzinfo=UTC)
TODAY = datetime(2026, 12, 1, 8, 0, tzinfo=UTC)  # a time earlier today for reviews
EASY_INTERVAL = timedelta(days=8)


@pytest.fixture(autouse=True)
def _now(set_now: Callable[[datetime], None]) -> None:
    set_now(NOW)


class Content:
    """Topics, lessons, cards and reviews created through the API."""

    def __init__(self, client: TestClient) -> None:
        self.client = client
        self._topics = 0

    def topic(self, position: int = 0) -> str:
        self._topics += 1
        response = self.client.post(
            "/topics",
            json={
                "slug": f"topic-{self._topics}",
                "name": f"Topic {self._topics}",
                "kind": "phase",
                "position": position,
            },
        )
        assert response.status_code == 201, response.text
        return response.json()["id"]

    def lesson(self, topic_id: str | None = None, status: str = "active") -> str:
        if topic_id is None:
            topic_id = self.topic()
        response = self.client.post(
            "/lessons",
            json={
                "topic_id": topic_id,
                "type": "text",
                "title": "Lesson",
                "body_md": "Body",
                "status": "active" if status == "active" else "inbox",
            },
        )
        assert response.status_code == 201, response.text
        lesson_id = response.json()["id"]
        if status == "archived":
            self.set_status(lesson_id, "archived")
        return lesson_id

    def set_status(self, lesson_id: str, status: str) -> None:
        response = self.client.patch(f"/lessons/{lesson_id}", json={"status": status})
        assert response.status_code == 200, response.text

    def card(self, lesson_id: str) -> str:
        response = self.client.post(
            "/cards",
            json={"lesson_id": lesson_id, "type": "recall", "prompt": "Q?", "answer": "A"},
        )
        assert response.status_code == 201, response.text
        return response.json()["id"]

    def review(self, card_id: str, rating: int, at: datetime) -> dict[str, Any]:
        response = self.client.post(
            "/reviews",
            json={
                "id": str(uuid.uuid4()),
                "card_id": card_id,
                "rating": rating,
                "reviewed_at": at.isoformat(),
                "duration_ms": 5000,
            },
        )
        assert response.status_code == 201, response.text
        return response.json()["card"]

    def review_card(self, lesson_id: str, due: datetime) -> str:
        """A card in state `review` due at `due` (rated Easy 8 days before)."""
        card_id = self.card(lesson_id)
        card = self.review(card_id, 4, due - EASY_INTERVAL)
        assert card["state"] == "review"
        assert _at(card["due"]) == due
        return card_id

    def due_cards(self, count: int, start: datetime | None = None) -> list[str]:
        """`count` review cards, due a minute apart from `start`, in a lesson that is
        never new (every card was reviewed before today)."""
        start = start or datetime(2026, 11, 30, 9, 0, tzinfo=UTC)
        lesson_id = self.lesson()
        return [self.review_card(lesson_id, start + timedelta(minutes=i)) for i in range(count)]

    def reviewed_today(self, count: int, rating: int = 4) -> list[str]:
        """`count` old cards (outside any new lesson) reviewed earlier today."""
        cards = self.due_cards(count, start=datetime(2026, 11, 20, 9, 0, tzinfo=UTC))
        for card_id in cards:
            self.review(card_id, rating, TODAY)
        return cards


@pytest.fixture
def content(client: TestClient) -> Content:
    return Content(client)


def _at(value: str) -> datetime:
    return datetime.fromisoformat(value)


def _session(client: TestClient, tz: str = VILNIUS, expected: int = 200) -> dict[str, Any]:
    response = client.get("/session/today", params={"tz": tz})
    assert response.status_code == expected, response.text
    return response.json()


def _ids(cards: list[dict[str, Any]]) -> list[str]:
    return [card["id"] for card in cards]


def _new_lesson_id(body: dict[str, Any]) -> str | None:
    return None if body["new_lesson"] is None else body["new_lesson"]["lesson"]["id"]


def _set_position(db_session: Session, lesson_id: str, position: int) -> None:
    lesson = db_session.get(Lesson, uuid.UUID(lesson_id))
    assert lesson is not None
    lesson.position = position
    db_session.commit()


def test_fr01_due_reviews_up_to_the_end_of_the_local_day(
    client: TestClient, content: Content, set_now: Callable[[datetime], None]
) -> None:
    set_now(datetime(2026, 12, 1, 8, 0, tzinfo=UTC))
    lesson_id = content.lesson()
    first = content.review_card(lesson_id, datetime(2026, 11, 30, 9, 0, tzinfo=UTC))
    second = content.review_card(lesson_id, datetime(2026, 12, 1, 20, 0, tzinfo=UTC))
    content.review_card(lesson_id, datetime(2026, 12, 2, 9, 0, tzinfo=UTC))

    body = _session(client)

    assert body["date"] == "2026-12-01"
    assert body["tz"] == VILNIUS
    assert _at(body["day_start"]) == datetime(2026, 11, 30, 22, 0, tzinfo=UTC)
    assert _at(body["day_end"]) == datetime(2026, 12, 1, 22, 0, tzinfo=UTC)
    assert _ids(body["reviews"]) == [first, second]
    for card in body["reviews"]:
        assert card["state"] == "review"
        for field in ("step", "stability", "difficulty", "due", "reps", "lapses", "last_review"):
            assert field in card, field
    assert body["reviews_due_total"] == 2
    assert body["reviews_done_today"] == 0
    assert body["new_lesson"] is None


def test_fr01_day_boundary_follows_the_device_time_zone(
    client: TestClient, content: Content, set_now: Callable[[datetime], None]
) -> None:
    set_now(datetime(2026, 12, 1, 22, 30, tzinfo=UTC))
    card_id = content.review_card(content.lesson(), datetime(2026, 12, 2, 21, 0, tzinfo=UTC))

    vilnius = _session(client, VILNIUS)
    utc = _session(client, "UTC")

    assert vilnius["date"] == "2026-12-02"
    assert _ids(vilnius["reviews"]) == [card_id]
    assert utc["date"] == "2026-12-01"
    assert utc["reviews"] == []


def test_fr01_daylight_saving_day(client: TestClient, set_now: Callable[[datetime], None]) -> None:
    set_now(datetime(2026, 10, 25, 12, 0, tzinfo=UTC))

    body = _session(client)

    assert body["date"] == "2026-10-25"
    assert _at(body["day_start"]) == datetime(2026, 10, 24, 21, 0, tzinfo=UTC)
    assert _at(body["day_end"]) == datetime(2026, 10, 25, 22, 0, tzinfo=UTC)


def _error_fields(response: Any) -> set[str]:
    return {str(part) for error in response.json()["detail"] for part in error["loc"]}


@pytest.mark.parametrize(
    "params",
    [
        {},
        {"tz": "Mars/Base"},
        {"tz": "Europe"},
        {"tz": "+02:00"},
        {"tz": "../../etc/passwd"},
        {"tz": ""},
        {"tz": "A" * 65},
    ],
)
def test_fr01_missing_or_unknown_time_zone(client: TestClient, params: dict[str, str]) -> None:
    response = client.get("/session/today", params=params)

    assert response.status_code == 422, response.text
    assert "tz" in _error_fields(response)


def test_fr01_at_most_20_reviews_by_default(client: TestClient, content: Content) -> None:
    cards = content.due_cards(25)

    body = _session(client)

    assert _ids(body["reviews"]) == cards[:20]
    assert body["reviews_due_total"] == 25
    assert body["reviews_done_today"] == 0


def test_fr01_the_limit_is_per_local_day(client: TestClient, content: Content) -> None:
    content.reviewed_today(20)
    content.due_cards(25)

    body = _session(client)

    assert body["reviews"] == []
    assert body["reviews_done_today"] == 20
    assert body["reviews_due_total"] == 25


def test_fr01_the_limit_counts_cards_reviewed_today(client: TestClient, content: Content) -> None:
    content.reviewed_today(5)
    cards = content.due_cards(25)

    body = _session(client)

    assert _ids(body["reviews"]) == cards[:15]
    assert body["reviews_done_today"] == 5
    assert body["reviews_due_total"] == 25


def test_fr01_reviews_merge_again_and_fresh_cards_by_due_then_id(
    client: TestClient, content: Content
) -> None:
    content.reviewed_today(4)
    again = content.due_cards(1, start=datetime(2026, 11, 25, 9, 0, tzinfo=UTC))[0]
    relearning = content.review(again, 1, TODAY)
    again_due = _at(relearning["due"])
    assert again_due == TODAY + timedelta(minutes=10)
    # Fresh cards due 08:00, 08:01, ... today: the one due 08:10 ties with the Again card.
    start = TODAY
    fresh = content.due_cards(25, start=start)
    dues = {card_id: start + timedelta(minutes=i) for i, card_id in enumerate(fresh)}
    dues[again] = again_due

    body = _session(client)

    assert body["reviews_done_today"] == 5
    assert body["reviews_due_total"] == 26
    expected = sorted([*fresh[:15], again], key=lambda card_id: (dues[card_id], card_id))
    assert _ids(body["reviews"]) == expected


def test_fr01_equal_due_is_ordered_by_card_id(client: TestClient, content: Content) -> None:
    lesson_id = content.lesson()
    earlier = content.review_card(lesson_id, datetime(2026, 11, 30, 8, 0, tzinfo=UTC))
    same_due = datetime(2026, 11, 30, 9, 0, tzinfo=UTC)
    tied = [content.review_card(lesson_id, same_due) for _ in range(4)]

    body = _session(client)

    # Postgres orders uuid as unsigned bytes = lowercase hex string order.
    assert _ids(body["reviews"]) == [earlier, *sorted(tied)]


def test_fr01_cards_rated_again_today_come_back_after_the_cap(
    client: TestClient, content: Content
) -> None:
    easy = content.reviewed_today(19)
    again = content.due_cards(1, start=datetime(2026, 11, 25, 9, 0, tzinfo=UTC))[0]
    relearning = content.review(again, 1, TODAY)
    assert relearning["state"] == "relearning"
    content.due_cards(25)

    body = _session(client)

    assert _ids(body["reviews"]) == [again]
    assert again not in easy
    assert body["reviews_done_today"] == 20
    assert body["reviews_due_total"] == 26


def test_fr01_reviewing_the_same_card_twice_counts_once(
    client: TestClient, content: Content
) -> None:
    twice = content.due_cards(1, start=datetime(2026, 11, 25, 9, 0, tzinfo=UTC))[0]
    content.review(twice, 1, TODAY)
    graduated = content.review(twice, 4, TODAY + timedelta(minutes=11))
    assert graduated["state"] == "review"
    cards = content.due_cards(25)

    body = _session(client)

    assert body["reviews_done_today"] == 1
    assert _ids(body["reviews"]) == cards[:19]


def test_fr01_todays_lesson_cards_dont_use_review_slots(
    client: TestClient, content: Content
) -> None:
    content.reviewed_today(20)
    new_lesson = content.lesson()
    learning = content.card(new_lesson)
    unseen = content.card(new_lesson)
    assert content.review(learning, 3, TODAY)["state"] == "learning"

    body = _session(client)

    assert _new_lesson_id(body) == new_lesson
    lesson_cards = {card["id"]: card for card in body["new_lesson"]["cards"]}
    assert set(lesson_cards) == {learning, unseen}
    assert lesson_cards[learning]["state"] == "learning"
    assert body["reviews"] == []
    assert body["reviews_done_today"] == 20


def test_fr01_review_limit_is_configurable(connection: Connection) -> None:
    app: FastAPI = create_app(app_env(SESSION_MAX_REVIEWS="5"))
    app.dependency_overrides[get_session] = session_override(connection)
    app.dependency_overrides[get_now] = lambda: NOW
    with TestClient(app, headers=AUTH) as client:
        cards = Content(client).due_cards(8)

        body = _session(client)

    assert _ids(body["reviews"]) == cards[:5]
    assert body["reviews_due_total"] == 8


def test_fr01_only_active_lessons_count(client: TestClient, content: Content) -> None:
    yesterday = datetime(2026, 11, 30, 9, 0, tzinfo=UTC)
    for status in ("inbox", "archived"):
        lesson_id = content.lesson(status="inbox")
        content.card(lesson_id)
        content.review_card(lesson_id, yesterday)
        if status == "archived":
            answered_today = content.review_card(lesson_id, yesterday)
            content.review(answered_today, 1, TODAY)  # relearning, due today
            content.set_status(lesson_id, "archived")

    body = _session(client)

    assert body["reviews"] == []
    assert body["reviews_due_total"] == 0
    # Answers given today count whatever the status of the card's lesson.
    assert body["reviews_done_today"] == 1
    assert body["new_lesson"] is None


def _sorted_card_ids(cards: list[dict[str, Any]]) -> list[str]:
    return [c["id"] for c in sorted(cards, key=lambda c: (_at(c["created_at"]), c["id"]))]


def test_fr01_new_lesson_pick_order(
    client: TestClient, content: Content, db_session: Session
) -> None:
    t0 = content.topic(position=0)
    t1 = content.topic(position=1)
    lesson_b = content.lesson(t1)
    lesson_a2 = content.lesson(t0)
    lesson_a1 = content.lesson(t0)
    _set_position(db_session, lesson_a2, 1)
    _set_position(db_session, lesson_a1, 0)
    _set_position(db_session, lesson_b, 0)
    a1_cards = {content.card(lesson_a1), content.card(lesson_a1)}
    for lesson_id in (lesson_a2, lesson_b):
        content.card(lesson_id)

    body = _session(client)

    assert _new_lesson_id(body) == lesson_a1
    cards = body["new_lesson"]["cards"]
    assert set(_ids(cards)) == a1_cards
    assert _ids(cards) == _sorted_card_ids(cards)

    content.set_status(lesson_a1, "archived")

    assert _new_lesson_id(_session(client)) == lesson_a2


def _set_created_at(db_session: Session, model: type[Any], row_id: str, at: datetime) -> None:
    row = db_session.get(model, uuid.UUID(row_id))
    assert row is not None
    row.created_at = at
    db_session.commit()


def test_fr01_new_lesson_ties_break_on_created_at_then_id(
    client: TestClient, content: Content, db_session: Session
) -> None:
    topic_id = content.topic()
    late, pair_x, pair_y = (content.lesson(topic_id) for _ in range(3))
    early = datetime(2026, 11, 1, tzinfo=UTC)
    for lesson_id, at in ((late, early + timedelta(days=1)), (pair_x, early), (pair_y, early)):
        _set_position(db_session, lesson_id, 0)
        _set_created_at(db_session, Lesson, lesson_id, at)
        content.card(lesson_id)
    first, second = sorted([pair_x, pair_y])

    assert _new_lesson_id(_session(client)) == first
    content.set_status(first, "archived")
    assert _new_lesson_id(_session(client)) == second
    content.set_status(second, "archived")
    assert _new_lesson_id(_session(client)) == late


def test_fr01_new_lesson_cards_order_by_created_at_then_id(
    client: TestClient, content: Content, db_session: Session
) -> None:
    lesson_id = content.lesson()
    late, pair_x, pair_y = (content.card(lesson_id) for _ in range(3))
    early = datetime(2026, 11, 1, tzinfo=UTC)
    for card_id, at in ((late, early + timedelta(days=1)), (pair_x, early), (pair_y, early)):
        _set_created_at(db_session, Card, card_id, at)

    body = _session(client)

    assert _ids(body["new_lesson"]["cards"]) == [*sorted([pair_x, pair_y]), late]


def _set_card_times(db_session: Session, card_id: str, at: datetime) -> None:
    """Pin a new card's `created_at` and `due` (the database's clock would set both)."""
    card = db_session.get(Card, uuid.UUID(card_id))
    assert card is not None
    card.created_at = at
    card.due = at
    db_session.commit()


def test_fr01_a_lesson_with_a_reviewed_card_is_no_longer_new(
    client: TestClient, content: Content, db_session: Session
) -> None:
    topic_id = content.topic()
    lesson_a1 = content.lesson(topic_id)
    lesson_a2 = content.lesson(topic_id)
    reviewed = content.card(lesson_a1)
    unseen = [content.card(lesson_a1), content.card(lesson_a1)]
    a2_cards = {content.card(lesson_a2), content.card(lesson_a2)}
    for i, card_id in enumerate(unseen):
        _set_card_times(db_session, card_id, datetime(2026, 11, 29, 9, i, tzinfo=UTC))
    yesterday = datetime(2026, 11, 30, 9, 0, tzinfo=UTC)
    card = content.review(reviewed, 4, yesterday)
    assert _at(card["due"]) == yesterday + EASY_INTERVAL

    body = _session(client)

    assert _new_lesson_id(body) == lesson_a2
    assert set(_ids(body["new_lesson"]["cards"])) == a2_cards
    assert _ids(body["reviews"]) == unseen
    assert all(card["state"] == "new" for card in body["reviews"])
    assert body["reviews_due_total"] == 2


def test_fr01_a_card_added_to_a_learned_lesson_is_reviewed_not_re_taught(
    client: TestClient, content: Content, db_session: Session
) -> None:
    topic_id = content.topic()
    lesson_l = content.lesson(topic_id)
    lesson_m = content.lesson(topic_id)
    for _ in range(2):
        content.review_card(lesson_l, datetime(2026, 12, 5, 9, 0, tzinfo=UTC))
    m_cards = {content.card(lesson_m) for _ in range(3)}
    response = client.post(
        "/cards",
        json={
            "lesson_id": lesson_l,
            "type": "explain_back",
            "prompt": "Explain why Lithuanian text costs more tokens.",
            "answer": "Tokenizers favour English; Lithuanian splits into more tokens.",
        },
    )
    assert response.status_code == 201, response.text
    explain = response.json()["id"]
    _set_card_times(db_session, explain, NOW - timedelta(hours=1))

    body = _session(client)

    assert _new_lesson_id(body) == lesson_m
    assert set(_ids(body["new_lesson"]["cards"])) == m_cards
    assert _ids(body["reviews"]) == [explain]
    assert body["reviews"][0]["state"] == "new"
    assert body["reviews_due_total"] == 1


def test_fr01_new_cards_of_learned_lessons_use_review_slots(
    connection: Connection, db_session: Session
) -> None:
    app: FastAPI = create_app(app_env(SESSION_MAX_REVIEWS="2"))
    app.dependency_overrides[get_session] = session_override(connection)
    app.dependency_overrides[get_now] = lambda: NOW
    with TestClient(app, headers=AUTH) as client:
        content = Content(client)
        added = []
        for minute in range(3):
            lesson_id = content.lesson()
            content.review_card(lesson_id, datetime(2026, 12, 5, 9, 0, tzinfo=UTC))
            card_id = content.card(lesson_id)
            _set_card_times(db_session, card_id, datetime(2026, 11, 30, 9, minute, tzinfo=UTC))
            added.append(card_id)

        body = _session(client)

    assert _ids(body["reviews"]) == added[:2]
    assert body["reviews_due_total"] == 3
    assert body["reviews_done_today"] == 0
    assert body["new_lesson"] is None


def test_fr01_an_untouched_lesson_keeps_all_its_cards(client: TestClient, content: Content) -> None:
    lesson_id = content.lesson()
    cards = {content.card(lesson_id) for _ in range(3)}

    body = _session(client)

    assert _new_lesson_id(body) == lesson_id
    assert set(_ids(body["new_lesson"]["cards"])) == cards
    assert body["reviews"] == []


def test_fr01_one_new_lesson_per_day(
    client: TestClient, content: Content, set_now: Callable[[datetime], None]
) -> None:
    topic_id = content.topic()
    lesson_a1 = content.lesson(topic_id)
    lesson_a2 = content.lesson(topic_id)
    content.card(lesson_a2)
    for card_id in (content.card(lesson_a1), content.card(lesson_a1)):
        assert content.review(card_id, 4, TODAY)["state"] == "review"

    today = _session(client)

    assert _new_lesson_id(today) == lesson_a1
    assert today["new_lesson"]["cards"] == []
    assert today["reviews_done_today"] == 0

    set_now(NOW + timedelta(days=1))
    tomorrow = _session(client)

    assert tomorrow["date"] == "2026-12-02"
    assert _new_lesson_id(tomorrow) == lesson_a2


def test_fr01_lessons_without_cards_are_skipped(client: TestClient, content: Content) -> None:
    topic_id = content.topic()
    content.lesson(topic_id)
    second = content.lesson(topic_id)
    content.card(second)

    assert _new_lesson_id(_session(client)) == second


def test_fr01_nothing_to_learn(client: TestClient, content: Content) -> None:
    content.lesson()

    body = _session(client)

    assert body["reviews"] == []
    assert body["reviews_due_total"] == 0
    assert body["reviews_done_today"] == 0
    assert body["new_lesson"] is None


def test_fr01_session_needs_a_token(anon_client: TestClient) -> None:
    response = anon_client.get("/session/today", params={"tz": "UTC"})

    assert response.status_code == 401
