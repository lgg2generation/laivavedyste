"""FR-03: lessons of four types, grouped by topic."""

import uuid

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from learn_backend.models import Lesson, LessonType

YOUTUBE = "https://www.youtube.com/watch?v=zjkBMFhNj_g"


def _lesson_count(db_session: Session) -> int:
    return db_session.scalar(select(func.count()).select_from(Lesson)) or 0


def _topic(client: TestClient, slug: str = "phase-1") -> str:
    response = client.post("/topics", json={"slug": slug, "name": slug, "kind": "phase"})
    assert response.status_code == 201, response.text
    return response.json()["id"]


@pytest.fixture
def topic_id(client: TestClient) -> str:
    return _topic(client)


def _text_body(topic_id: str, **fields: object) -> dict:
    return {
        "topic_id": topic_id,
        "type": "text",
        "title": "Tokens",
        "body_md": "# Tokens\nA token is…",
        **fields,
    }


def _create(client: TestClient, body: dict) -> dict:
    response = client.post("/lessons", json=body)
    assert response.status_code == 201, response.text
    return response.json()


def _error_fields(response) -> set[str]:
    return {str(part) for error in response.json()["detail"] for part in error["loc"]}


def _ids(response) -> list[str]:
    assert response.status_code == 200, response.text
    return [lesson["id"] for lesson in response.json()]


def test_fr03_create_a_text_lesson(client: TestClient, topic_id: str) -> None:
    response = client.post("/lessons", json=_text_body(topic_id))

    assert response.status_code == 201
    body = response.json()
    uuid.UUID(body["id"])
    assert body["status"] == "inbox"
    assert body["body_md"] == "# Tokens\nA token is…"
    fetched = client.get(f"/lessons/{body['id']}")
    assert fetched.status_code == 200
    assert fetched.json() == body


def test_fr03_create_a_lesson_as_active(
    client: TestClient, topic_id: str, db_session: Session
) -> None:
    active = client.post("/lessons", json=_text_body(topic_id, status="active"))

    assert active.status_code == 201
    assert active.json()["status"] == "active"
    assert active.json()["id"] in _ids(client.get("/lessons", params={"status": "active"}))

    before = _lesson_count(db_session)
    archived = client.post("/lessons", json=_text_body(topic_id, status="archived"))
    assert archived.status_code == 422
    assert _lesson_count(db_session) == before


@pytest.mark.parametrize("body_md", [None, ""])
def test_fr03_text_lesson_without_a_body(
    client: TestClient, topic_id: str, body_md: str | None
) -> None:
    body = _text_body(topic_id)
    if body_md is None:
        del body["body_md"]
    else:
        body["body_md"] = body_md

    response = client.post("/lessons", json=body)

    assert response.status_code == 422
    assert "body_md" in _error_fields(response)


def test_fr03_create_a_youtube_clip_lesson(client: TestClient, topic_id: str) -> None:
    body = {
        "topic_id": topic_id,
        "type": "youtube",
        "title": "MCP talk",
        "media_url": YOUTUBE,
        "video_start_s": 60,
        "video_end_s": 300,
    }

    response = client.post("/lessons", json=body)

    assert response.status_code == 201
    assert (response.json()["video_start_s"], response.json()["video_end_s"]) == (60, 300)


@pytest.mark.parametrize(
    "overrides",
    [
        {"video_start_s": 300, "video_end_s": 60},
        {"video_start_s": 60, "video_end_s": 60},
        {"video_start_s": -1},
        {"media_url": "https://vimeo.com/123"},
    ],
)
def test_fr03_youtube_lesson_with_a_bad_clip_or_url(
    client: TestClient, topic_id: str, db_session: Session, overrides: dict
) -> None:
    body = {"topic_id": topic_id, "type": "youtube", "title": "Talk", "media_url": YOUTUBE}
    body.update(overrides)

    response = client.post("/lessons", json=body)

    assert response.status_code == 422
    assert _lesson_count(db_session) == 0


def test_fr03_clip_times_on_a_non_video_lesson(client: TestClient, topic_id: str) -> None:
    response = client.post("/lessons", json=_text_body(topic_id, video_start_s=10))

    assert response.status_code == 422
    assert "video_start_s" in _error_fields(response)


def test_fr03_image_and_link_lessons_need_their_url(client: TestClient, topic_id: str) -> None:
    image = {"topic_id": topic_id, "type": "image", "title": "Diagram"}
    link = {"topic_id": topic_id, "type": "link", "title": "Paper"}

    assert client.post("/lessons", json=image).status_code == 422
    bad_link = {**link, "source_url": "ftp://example.com/paper.pdf"}
    assert client.post("/lessons", json=bad_link).status_code == 422

    good_image = {**image, "media_url": "https://example.com/diagram.png"}
    assert client.post("/lessons", json=good_image).status_code == 201
    good_link = {**link, "source_url": "https://example.com/paper.pdf"}
    assert client.post("/lessons", json=good_link).status_code == 201


@pytest.mark.parametrize("overrides", [{"topic_id": str(uuid.uuid4())}, {"type": "podcast"}])
def test_fr03_unknown_topic_or_lesson_type(
    client: TestClient, topic_id: str, db_session: Session, overrides: dict
) -> None:
    response = client.post("/lessons", json={**_text_body(topic_id), **overrides})

    assert response.status_code == 422
    assert _lesson_count(db_session) == 0


def test_fr03_update_a_lessons_status(client: TestClient, topic_id: str) -> None:
    lesson = _create(client, _text_body(topic_id))

    response = client.patch(f"/lessons/{lesson['id']}", json={"status": "active"})

    assert response.status_code == 200
    assert response.json()["status"] == "active"
    assert lesson["id"] not in _ids(client.get("/lessons", params={"status": "inbox"}))
    assert lesson["id"] in _ids(client.get("/lessons", params={"status": "active"}))


@pytest.mark.parametrize("change", [{"body_md": ""}, {"type": "link"}, {"body_md": None}])
def test_fr03_update_that_breaks_the_type_rules(
    client: TestClient, topic_id: str, change: dict
) -> None:
    lesson = _create(client, _text_body(topic_id))

    response = client.patch(f"/lessons/{lesson['id']}", json=change)

    assert response.status_code == 422
    fetched = client.get(f"/lessons/{lesson['id']}").json()
    assert (fetched["body_md"], fetched["type"]) == (lesson["body_md"], "text")


def test_fr03_update_checks_the_merged_state(client: TestClient, topic_id: str) -> None:
    body = {
        "topic_id": topic_id,
        "type": "youtube",
        "title": "Talk",
        "media_url": YOUTUBE,
        "video_start_s": 60,
        "video_end_s": 300,
    }
    lesson = _create(client, body)

    response = client.patch(f"/lessons/{lesson['id']}", json={"video_start_s": 400})

    assert response.status_code == 422
    assert "video_end_s" in _error_fields(response)
    assert client.get(f"/lessons/{lesson['id']}").json()["video_start_s"] == 60


def test_fr03_move_a_lesson_to_another_topic(client: TestClient, topic_id: str) -> None:
    _create(client, _text_body(topic_id))
    lesson = _create(client, _text_body(topic_id))
    assert lesson["position"] == 1
    other = _topic(client, "phase-2")
    _create(client, _text_body(other))

    moved = client.patch(f"/lessons/{lesson['id']}", json={"topic_id": other})
    assert moved.status_code == 200
    assert moved.json()["position"] == lesson["position"]
    assert lesson["id"] in _ids(client.get("/lessons", params={"topic_id": other}))

    unknown = client.patch(f"/lessons/{lesson['id']}", json={"topic_id": str(uuid.uuid4())})
    assert unknown.status_code == 422
    assert client.get(f"/lessons/{lesson['id']}").json()["topic_id"] == other


def test_fr03_list_lessons_by_topic(client: TestClient) -> None:
    topic_a, topic_b = _topic(client, "a"), _topic(client, "b")
    a_ids = {_create(client, _text_body(topic_a))["id"] for _ in range(2)}
    _create(client, _text_body(topic_b))

    listed = _ids(client.get("/lessons", params={"topic_id": topic_a}))

    assert sorted(listed) == sorted(a_ids)


def test_fr03_delete_a_lesson(client: TestClient, topic_id: str) -> None:
    lesson = _create(client, _text_body(topic_id))

    assert client.delete(f"/lessons/{lesson['id']}").status_code == 204
    assert client.get(f"/lessons/{lesson['id']}").status_code == 404


def test_fr03_delete_blocked_by_references(client: TestClient, topic_id: str) -> None:
    lesson = _create(client, _text_body(topic_id))
    card = client.post(
        "/cards",
        json={"lesson_id": lesson["id"], "type": "recall", "prompt": "Q?", "answer": "A"},
    )
    assert card.status_code == 201, card.text

    assert client.delete(f"/topics/{topic_id}").status_code == 409
    assert client.get(f"/topics/{topic_id}").status_code == 200
    assert client.delete(f"/lessons/{lesson['id']}").status_code == 409
    assert client.get(f"/lessons/{lesson['id']}").status_code == 200


@pytest.mark.parametrize("method", ["GET", "PATCH", "DELETE"])
def test_fr03_unknown_lesson_id(client: TestClient, method: str) -> None:
    kwargs = {"json": {"title": "x"}} if method == "PATCH" else {}

    response = client.request(method, f"/lessons/{uuid.uuid4()}", **kwargs)

    assert response.status_code == 404


def _lesson_with_position(db_session: Session, topic_id: str, position: int) -> Lesson:
    lesson = Lesson(
        topic_id=uuid.UUID(topic_id),
        type=LessonType.text,
        title=f"Lesson {position}",
        body_md="# Body",
        position=position,
    )
    db_session.add(lesson)
    db_session.commit()
    return lesson


def test_fr03_lessons_are_listed_by_position(
    client: TestClient, topic_id: str, db_session: Session
) -> None:
    for position in (2, 0, 1):
        _lesson_with_position(db_session, topic_id, position)

    response = client.get("/lessons", params={"topic_id": topic_id})

    assert response.status_code == 200
    assert [lesson["position"] for lesson in response.json()] == [0, 1, 2]


def test_fr03_api_created_lesson_goes_last_in_its_topic(
    client: TestClient, topic_id: str, db_session: Session
) -> None:
    for position in (1, 2, 3):
        _lesson_with_position(db_session, topic_id, position)

    created = _create(client, _text_body(topic_id))
    empty_topic = _topic(client, "empty")
    first = _create(client, _text_body(empty_topic))

    assert created["position"] == 4
    assert _ids(client.get("/lessons", params={"topic_id": topic_id}))[-1] == created["id"]
    assert first["position"] == 0


def test_fr03_lesson_position_is_read_only_through_the_api(
    client: TestClient, topic_id: str, db_session: Session
) -> None:
    before = _lesson_count(db_session)
    created = client.post("/lessons", json=_text_body(topic_id, position=3))
    assert created.status_code == 422
    assert _lesson_count(db_session) == before

    lesson = _create(client, _text_body(topic_id))
    patched = client.patch(f"/lessons/{lesson['id']}", json={"position": 3})
    assert patched.status_code == 422
    assert client.get(f"/lessons/{lesson['id']}").json()["position"] == lesson["position"]
