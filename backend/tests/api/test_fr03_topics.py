"""FR-03: topic create, list, read, update, delete."""

import uuid

import pytest
from fastapi.testclient import TestClient


def _create(client: TestClient, **fields: object) -> dict:
    body = {"slug": "phase-1", "name": "Phase 1: Foundations", "kind": "phase", **fields}
    response = client.post("/topics", json=body)
    assert response.status_code == 201, response.text
    return response.json()


def test_fr03_create_a_topic(client: TestClient) -> None:
    request = {"slug": "phase-1", "name": "Phase 1: Foundations", "kind": "phase"}

    response = client.post("/topics", json=request)

    assert response.status_code == 201
    body = response.json()
    uuid.UUID(body["id"])
    assert {k: body[k] for k in request} == request
    fetched = client.get(f"/topics/{body['id']}")
    assert fetched.status_code == 200
    assert fetched.json() == body


def test_fr03_update_a_topic(client: TestClient) -> None:
    topic = _create(client)

    response = client.patch(
        f"/topics/{topic['id']}", json={"name": "Phase 1: Basics", "position": 5}
    )

    assert response.status_code == 200
    assert (response.json()["name"], response.json()["position"]) == ("Phase 1: Basics", 5)
    fetched = client.get(f"/topics/{topic['id']}").json()
    assert (fetched["name"], fetched["position"]) == ("Phase 1: Basics", 5)
    assert (fetched["slug"], fetched["kind"]) == ("phase-1", "phase")


def test_fr03_duplicate_topic_slug(client: TestClient) -> None:
    _create(client, slug="mcp", kind="tag")

    response = client.post("/topics", json={"slug": "mcp", "name": "Again", "kind": "tag"})

    assert response.status_code == 409
    slugs = [t["slug"] for t in client.get("/topics").json()]
    assert slugs.count("mcp") == 1


def test_fr03_duplicate_slug_on_update(client: TestClient) -> None:
    _create(client, slug="mcp", kind="tag")
    other = _create(client, slug="rag", kind="tag")

    response = client.patch(f"/topics/{other['id']}", json={"slug": "mcp"})

    assert response.status_code == 409
    assert client.get(f"/topics/{other['id']}").json()["slug"] == "rag"


@pytest.mark.parametrize(
    "overrides",
    [{"slug": "Phase 1"}, {"kind": "chapter"}, {"slug": "-x"}, {"name": ""}, {"name": "x" * 121}],
)
def test_fr03_invalid_topic_slug_or_kind(client: TestClient, overrides: dict) -> None:
    body = {"slug": "phase-1", "name": "Phase 1", "kind": "phase", **overrides}

    response = client.post("/topics", json=body)

    assert response.status_code == 422
    assert client.get("/topics").json() == []


@pytest.mark.parametrize("body", [{"name": None}, {"kind": "chapter"}, {"id": str(uuid.uuid4())}])
def test_fr03_invalid_topic_update(client: TestClient, body: dict) -> None:
    topic = _create(client)

    assert client.patch(f"/topics/{topic['id']}", json=body).status_code == 422
    assert client.get(f"/topics/{topic['id']}").json() == topic


def test_fr03_topics_are_listed_in_position_order(client: TestClient) -> None:
    for slug, position in [("b", 2), ("c", 0), ("a", 1)]:
        _create(client, slug=slug, position=position)

    response = client.get("/topics")

    assert response.status_code == 200
    assert [t["position"] for t in response.json()] == [0, 1, 2]


def test_fr03_delete_a_topic(client: TestClient) -> None:
    topic = _create(client)

    assert client.delete(f"/topics/{topic['id']}").status_code == 204
    assert client.get(f"/topics/{topic['id']}").status_code == 404


@pytest.mark.parametrize("method", ["GET", "PATCH", "DELETE"])
def test_fr03_unknown_topic_id(client: TestClient, method: str) -> None:
    kwargs = {"json": {"name": "x"}} if method == "PATCH" else {}

    response = client.request(method, f"/topics/{uuid.uuid4()}", **kwargs)

    assert response.status_code == 404
