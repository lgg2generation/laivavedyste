"""FR-14: `POST /ingest` queues a URL once per canonical form; items can be listed and read."""

import uuid
from datetime import UTC, datetime

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import func, select, update
from sqlalchemy.orm import Session

from learn_backend.models import IngestItem, IngestStatus

QUEUED_URL = "https://WWW.Anthropic.com:443/news/mcp-update/?utm_source=x&b=2&a=1#top"
CANONICAL = "https://www.anthropic.com/news/mcp-update?a=1&b=2"


def _count(db_session: Session) -> int:
    return db_session.scalar(select(func.count()).select_from(IngestItem)) or 0


def test_fr14_queue_a_url(client: TestClient, db_session: Session) -> None:
    response = client.post("/ingest", json={"url": QUEUED_URL, "note": "MCP spec change"})

    assert response.status_code == 201, response.text
    body = response.json()
    assert body["created"] is True
    item = body["item"]
    assert item["status"] == "new"
    assert item["origin"] == "webhook"
    assert item["url"] == QUEUED_URL
    assert item["canonical_url"] == CANONICAL
    assert item["note"] == "MCP spec change"
    assert item["relevance"] is None
    assert item["title"] is None
    assert item["lesson_id"] is None
    assert "content_hash" not in item
    rows = db_session.scalars(select(IngestItem).where(IngestItem.canonical_url == CANONICAL))
    assert len(list(rows)) == 1


def test_fr14_the_same_article_again_is_not_queued_twice(
    client: TestClient, db_session: Session
) -> None:
    first = client.post("/ingest", json={"url": QUEUED_URL, "note": "MCP spec change"}).json()

    response = client.post(
        "/ingest", json={"url": "https://www.anthropic.com/news/mcp-update?b=2&a=1&fbclid=abc"}
    )

    assert response.status_code == 200, response.text
    body = response.json()
    assert body["created"] is False
    assert body["item"]["id"] == first["item"]["id"]
    assert body["item"]["note"] == "MCP spec change"
    assert _count(db_session) == 1


@pytest.mark.parametrize(
    "body",
    [
        {"url": "ftp://example.com/a"},
        {"url": "not a url"},
        {"url": "https://user:pw@example.com/"},
        {"url": "https://example.com/" + "a" * 2029},  # 2049 characters
        {"url": "https://example.com/a", "note": "n" * 501},
        {},
        {"url": "https://example.com/a", "force": True},
        {"url": "https://example.com/a", "note": "nul\x00"},
        {"url": "https://example.com:99999/"},
    ],
)
def test_fr14_invalid_ingest_bodies(client: TestClient, db_session: Session, body: dict) -> None:
    before = _count(db_session)

    response = client.post("/ingest", json=body)

    assert response.status_code == 422, response.text
    assert _count(db_session) == before


def test_fr14_a_url_of_2048_characters_is_accepted(client: TestClient) -> None:
    url = "https://example.com/" + "a" * 2028

    assert client.post("/ingest", json={"url": url}).status_code == 201


def _queued(client: TestClient, path: str) -> str:
    response = client.post("/ingest", json={"url": f"https://example.com/{path}"})
    assert response.status_code == 201, response.text
    return response.json()["item"]["id"]


def test_fr14_list_and_read_items(client: TestClient, db_session: Session) -> None:
    ids = {name: _queued(client, name) for name in ("a", "b", "c")}
    for name, hour, status in (
        ("a", 10, IngestStatus.skipped),
        ("b", 11, IngestStatus.new),
        ("c", 12, IngestStatus.skipped),
    ):
        db_session.execute(
            update(IngestItem)
            .where(IngestItem.id == uuid.UUID(ids[name]))
            .values(created_at=datetime(2026, 12, 1, hour, tzinfo=UTC), status=status)
        )
    db_session.commit()

    skipped = client.get("/ingest/items", params={"status": "skipped"})
    everything = client.get("/ingest/items")
    one = client.get(f"/ingest/items/{ids['b']}")
    missing = client.get(f"/ingest/items/{uuid.uuid4()}")

    assert skipped.status_code == 200
    assert [item["id"] for item in skipped.json()] == [ids["c"], ids["a"]]
    assert [item["id"] for item in everything.json()] == [ids["c"], ids["b"], ids["a"]]
    assert one.status_code == 200
    assert one.json()["status"] == "new"
    assert missing.status_code == 404


def test_fr14_unknown_status_filter_is_a_422(client: TestClient) -> None:
    assert client.get("/ingest/items", params={"status": "bogus"}).status_code == 422


def test_fr14_ingest_needs_a_token(anon_client: TestClient, db_session: Session) -> None:
    before = _count(db_session)
    responses = [
        anon_client.post("/ingest", json={"url": "https://example.com/x"}),
        anon_client.get("/ingest/items"),
        anon_client.get(f"/ingest/items/{uuid.uuid4()}"),
    ]

    assert [r.status_code for r in responses] == [401, 401, 401]
    assert _count(db_session) == before
