"""FR-11 / FR-13 / SEC-01 through the HTTP API: pipeline lessons stay out of the deck."""

from fastapi.testclient import TestClient
from sqlalchemy.orm import Session

from drafthelpers import valid_draft
from pipelinehelpers import add_item, add_topic, provider, run, score


def _active_ids(client: TestClient) -> set[str]:
    response = client.get("/lessons", params={"status": "active"})
    assert response.status_code == 200, response.text
    return {lesson["id"] for lesson in response.json()}


def test_fr13_a_drafted_lesson_is_not_in_the_deck(client: TestClient, db_session: Session) -> None:
    add_topic(db_session, "phase-1")
    item = add_item(db_session)

    run(db_session, provider(score(8, "MCP spec change", "phase-1"), valid_draft()))

    db_session.refresh(item)
    assert item.lesson_id is not None
    assert str(item.lesson_id) not in _active_ids(client)
    assert client.get(f"/lessons/{item.lesson_id}").json()["status"] == "inbox"


def test_sec01_a_draft_cannot_approve_itself(client: TestClient, db_session: Session) -> None:
    before = _active_ids(client)
    item = add_item(db_session)
    sneaky = {**valid_draft(), "status": "active"}

    run(db_session, provider(score(), sneaky, sneaky))

    db_session.refresh(item)
    assert item.status.value == "failed"
    assert _active_ids(client) == before


def test_fr13_a_drafted_lesson_cannot_be_deleted_from_under_its_item(
    client: TestClient, db_session: Session
) -> None:
    item = add_item(db_session)
    run(db_session, provider(score(), valid_draft(cards=3)))
    db_session.refresh(item)
    inbox = client.get("/inbox").json()
    entry = next(e for e in inbox if e["lesson"]["id"] == str(item.lesson_id))
    cards = entry["cards"]
    for card in cards:
        assert client.delete(f"/cards/{card['id']}").status_code == 204

    response = client.delete(f"/lessons/{item.lesson_id}")

    assert response.status_code == 409, response.text
    assert client.get(f"/lessons/{item.lesson_id}").status_code == 200
