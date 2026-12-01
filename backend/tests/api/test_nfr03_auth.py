"""NFR-03: every content route needs a device bearer token; /health does not."""

import hashlib
import uuid

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import Connection
from sqlalchemy.orm import Session

from apihelpers import TEST_TOKEN, app_env
from dbfixtures import session_override
from learn_backend.config import ConfigError
from learn_backend.db import get_session
from learn_backend.guard import MAX_BODY_BYTES
from learn_backend.main import create_app


def _assert_unauthorized(response) -> None:
    assert response.status_code == 401
    assert response.headers["www-authenticate"] == "Bearer"
    assert response.json() == {"detail": "unauthorized"}


def test_nfr03_request_without_a_token(anon_client: TestClient) -> None:
    _assert_unauthorized(anon_client.get("/topics"))


@pytest.mark.parametrize(
    "authorization",
    ["Bearer not-a-real-token", f"Basic {TEST_TOKEN}", "Bearer", "Bearer ", TEST_TOKEN],
)
def test_nfr03_request_with_a_wrong_token_or_scheme(
    anon_client: TestClient, authorization: str
) -> None:
    response = anon_client.get("/lessons", headers={"Authorization": authorization})

    _assert_unauthorized(response)
    assert "not-a-real-token" not in response.text
    assert TEST_TOKEN not in response.text


def test_nfr03_request_with_a_valid_device_token(connection: Connection) -> None:
    token = "T-device-token-for-pixel8"
    digest = hashlib.sha256(token.encode()).hexdigest()
    app = create_app(app_env(API_TOKENS=f"pixel8:{digest}"))
    app.dependency_overrides[get_session] = session_override(connection)

    with TestClient(app) as client:
        response = client.get("/topics", headers={"Authorization": f"Bearer {token}"})

    assert response.status_code == 200


def test_nfr03_health_needs_no_token(anon_client: TestClient) -> None:
    response = anon_client.get("/health")

    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


@pytest.mark.parametrize("path", ["/docs", "/redoc", "/openapi.json"])
@pytest.mark.parametrize("with_token", [False, True])
def test_nfr03_api_docs_are_not_served(
    anon_client: TestClient, path: str, with_token: bool
) -> None:
    headers = {"Authorization": f"Bearer {TEST_TOKEN}"} if with_token else {}

    # Without a token every path but /health is a 401, so nothing reveals what exists.
    assert anon_client.get(path, headers=headers).status_code == (404 if with_token else 401)


@pytest.mark.parametrize("missing", ["API_TOKENS", "DATABASE_URL"])
def test_nfr03_create_app_refuses_missing_configuration(missing: str) -> None:
    env = app_env()
    del env[missing]

    with pytest.raises(ConfigError, match=missing):
        create_app(env)


def test_nfr03_unknown_route_needs_a_token_too(anon_client: TestClient) -> None:
    path = f"/nothing/{uuid.uuid4()}"

    _assert_unauthorized(anon_client.get(path))
    assert (
        anon_client.get(path, headers={"Authorization": f"Bearer {TEST_TOKEN}"}).status_code == 404
    )


def test_nfr03_malformed_body_without_a_token_is_401(
    anon_client: TestClient, db_session: Session
) -> None:
    response = anon_client.post(
        "/topics", content=b"{", headers={"Content-Type": "application/json"}
    )

    _assert_unauthorized(response)


def test_nfr03_oversized_body_is_413(client: TestClient) -> None:
    declared = client.post(
        "/topics",
        content=b"x" * (MAX_BODY_BYTES + 1),
        headers={"Content-Type": "application/json"},
    )
    streamed = client.post(
        "/topics",
        content=iter([b"x" * (MAX_BODY_BYTES // 2 + 1), b"x" * (MAX_BODY_BYTES // 2 + 1)]),
        headers={"Content-Type": "application/json"},
    )

    assert declared.status_code == 413
    assert streamed.status_code == 413
    assert streamed.json() == {"detail": "request body too large"}
    assert client.get("/topics").json() == []


ROUTES = [
    (method, path)
    for collection in ("topics", "lessons", "cards")
    for method, path in (
        ("POST", f"/{collection}"),
        ("GET", f"/{collection}"),
        ("GET", f"/{collection}/{{id}}"),
        ("PATCH", f"/{collection}/{{id}}"),
        ("DELETE", f"/{collection}/{{id}}"),
    )
]


@pytest.fixture
def seeded(client: TestClient) -> dict[str, dict]:
    topic = client.post("/topics", json={"slug": "phase-1", "name": "P1", "kind": "phase"})
    lesson = client.post(
        "/lessons",
        json={"topic_id": topic.json()["id"], "type": "text", "title": "T", "body_md": "B"},
    )
    card = client.post(
        "/cards",
        json={"lesson_id": lesson.json()["id"], "type": "recall", "prompt": "Q", "answer": "A"},
    )
    rows = {"topics": topic, "lessons": lesson, "cards": card}
    assert all(r.status_code == 201 for r in rows.values()), [r.text for r in rows.values()]
    return {name: r.json() for name, r in rows.items()}


def _snapshot(client: TestClient) -> dict[str, list]:
    return {name: client.get(f"/{name}").json() for name in ("topics", "lessons", "cards")}


@pytest.mark.parametrize(("method", "path"), ROUTES, ids=[f"{m}:{p}" for m, p in ROUTES])
def test_nfr03_every_content_route_is_protected(
    client: TestClient,
    anon_client: TestClient,
    seeded: dict[str, dict],
    method: str,
    path: str,
) -> None:
    collection = path.split("/")[1]
    row = seeded[collection]
    body = {k: v for k, v in row.items() if k not in ("id", "created_at", "updated_at")}
    before = _snapshot(client)

    kwargs = {"json": body} if method in ("POST", "PATCH") else {}
    response = anon_client.request(method, path.format(id=row["id"]), **kwargs)

    _assert_unauthorized(response)
    assert _snapshot(client) == before
