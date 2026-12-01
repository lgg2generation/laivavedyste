"""FR-11: new lessons wait in the inbox until approved (into the deck) or archived."""

import uuid
from datetime import UTC, datetime

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import update
from sqlalchemy.orm import Session

from drafthelpers import valid_draft
from learn_backend.models import Lesson, LessonStatus, LessonType, Topic
from pipelinehelpers import add_item, add_topic, provider, run, score


def _lesson(
    session: Session, topic: Topic, status: LessonStatus, position: int = 0, title: str = "L"
) -> Lesson:
    lesson = Lesson(
        topic_id=topic.id,
        type=LessonType.text,
        title=title,
        body_md="Body",
        status=status,
        position=position,
    )
    session.add(lesson)
    session.commit()
    return lesson


def _set_created(session: Session, lesson_id: uuid.UUID | str, hour: int) -> None:
    session.execute(
        update(Lesson)
        .where(Lesson.id == uuid.UUID(str(lesson_id)))
        .values(created_at=datetime(2026, 12, 1, hour, tzinfo=UTC))
    )
    session.commit()


def _lesson_json(client: TestClient, lesson_id: uuid.UUID | str) -> dict:
    response = client.get(f"/lessons/{lesson_id}")
    assert response.status_code == 200, response.text
    return response.json()


def test_fr11_the_inbox_lists_drafts_with_their_cards_and_score(
    client: TestClient, db_session: Session
) -> None:
    topic = add_topic(db_session, "phase-1")
    item = add_item(db_session, "https://example.com/mcp")
    run(db_session, provider(score(8, "MCP spec change", "phase-1"), valid_draft(cards=4)))
    db_session.refresh(item)
    pipeline_lesson = item.lesson_id
    assert pipeline_lesson is not None
    manual = client.post(
        "/lessons",
        json={"topic_id": str(topic.id), "type": "text", "title": "M", "body_md": "B"},
    )
    assert manual.status_code == 201, manual.text
    assert manual.json()["status"] == "inbox"
    _set_created(db_session, pipeline_lesson, 10)
    _set_created(db_session, manual.json()["id"], 11)
    active = _lesson(db_session, topic, LessonStatus.active, title="A")

    response = client.get("/inbox")

    assert response.status_code == 200, response.text
    entries = response.json()
    assert [entry["lesson"]["id"] for entry in entries] == [
        manual.json()["id"],
        str(pipeline_lesson),
    ]
    manual_entry, pipeline_entry = entries
    assert len(pipeline_entry["cards"]) == 4
    assert pipeline_entry["ingest"] == {
        "item_id": str(item.id),
        "url": "https://example.com/mcp",
        "relevance": 8,
        "reason": "MCP spec change",
    }
    assert manual_entry["cards"] == []
    assert manual_entry["ingest"] is None
    assert str(active.id) not in {entry["lesson"]["id"] for entry in entries}


def test_fr11_approve_moves_a_lesson_into_the_deck(client: TestClient, db_session: Session) -> None:
    topic = add_topic(db_session, "t")
    for position in (1, 2, 3):
        _lesson(db_session, topic, LessonStatus.active, position, title=f"A{position}")
    inbox = _lesson(db_session, topic, LessonStatus.inbox, position=2, title="P")

    response = client.post(f"/inbox/{inbox.id}/approve")

    assert response.status_code == 200, response.text
    assert response.json()["status"] == "active"
    assert response.json()["position"] == 4
    assert str(inbox.id) not in {e["lesson"]["id"] for e in client.get("/inbox").json()}
    listed = client.get("/lessons", params={"status": "active", "topic_id": str(topic.id)})
    assert [lesson["id"] for lesson in listed.json()][-1] == str(inbox.id)


def test_fr11_archive_keeps_a_lesson_out_of_the_deck(
    client: TestClient, db_session: Session
) -> None:
    topic = add_topic(db_session, "t")
    inbox = _lesson(db_session, topic, LessonStatus.inbox)

    response = client.post(f"/inbox/{inbox.id}/archive")

    assert response.status_code == 200, response.text
    assert response.json()["status"] == "archived"
    assert str(inbox.id) not in {e["lesson"]["id"] for e in client.get("/inbox").json()}
    active = client.get("/lessons", params={"status": "active"}).json()
    assert str(inbox.id) not in {lesson["id"] for lesson in active}


def test_fr11_only_inbox_lessons_can_be_approved_or_archived(
    client: TestClient, db_session: Session
) -> None:
    topic = add_topic(db_session, "t")
    active = _lesson(db_session, topic, LessonStatus.active, position=5)
    archived = _lesson(db_session, topic, LessonStatus.archived, position=7)
    before = {lesson.id: _lesson_json(client, lesson.id) for lesson in (active, archived)}

    responses = [
        client.post(f"/inbox/{active.id}/approve"),
        client.post(f"/inbox/{archived.id}/archive"),
    ]
    missing = client.post(f"/inbox/{uuid.uuid4()}/approve")

    for response in responses:
        assert response.status_code == 409, response.text
        assert response.json() == {"detail": "lesson is not in the inbox"}
    for lesson_id, old in before.items():
        new = _lesson_json(client, lesson_id)
        assert (new["status"], new["position"]) == (old["status"], old["position"])
    assert missing.status_code == 404


@pytest.mark.parametrize("action", ["approve", "archive"])
def test_fr11_inbox_routes_need_a_token(
    anon_client: TestClient, client: TestClient, db_session: Session, action: str
) -> None:
    topic = add_topic(db_session, "t")
    inbox = _lesson(db_session, topic, LessonStatus.inbox)

    responses = [anon_client.get("/inbox"), anon_client.post(f"/inbox/{inbox.id}/{action}")]

    assert [r.status_code for r in responses] == [401, 401]
    assert _lesson_json(client, inbox.id)["status"] == "inbox"
