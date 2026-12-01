"""FR-17: imported seed lessons through the HTTP API."""

from fastapi.testclient import TestClient
from sqlalchemy import select
from sqlalchemy.orm import Session

from learn_backend.models import Topic
from learn_backend.seeding.importer import import_seed
from seedhelpers import load


def test_fr17_imported_lessons_are_listed_active_and_in_order(
    client: TestClient, db_session: Session
) -> None:
    import_seed(db_session, load())
    db_session.flush()
    topic_id = db_session.scalar(select(Topic.id).where(Topic.slug == "phase-1"))

    response = client.get("/lessons", params={"status": "active", "topic_id": str(topic_id)})

    assert response.status_code == 200
    lessons = response.json()
    assert [(lesson["title"], lesson["position"]) for lesson in lessons] == [
        ("Tokens", 1),
        ("Context windows", 2),
        ("Sampling", 3),
    ]
    assert {lesson["status"] for lesson in lessons} == {"active"}
    assert "seed_key" not in response.text
