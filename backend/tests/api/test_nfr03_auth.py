"""NFR-03: every content route needs a device bearer token; /health does not."""

import hashlib
import uuid

import pytest
from fastapi.testclient import TestClient
from learn_backend.main import create_app
from sqlalchemy.orm import Session

from apihelpers import TEST_TOKEN, app_env
from learn_backend.config import ConfigError
from learn_backend.db import get_session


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


def test_nfr03_request_with_a_valid_device_token(db_session: Session) -> None:
    token = "T-device-token-for-pixel8"
    digest = hashlib.sha256(token.encode()).hexdigest()
    app = create_app(app_env(API_TOKENS=f"pixel8:{digest}"))
    app.dependency_overrides[get_session] = lambda: db_session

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

    assert anon_client.get(path, headers=headers).status_code == 404


@pytest.mark.parametrize("missing", ["API_TOKENS", "DATABASE_URL"])
def test_nfr03_create_app_refuses_missing_configuration(missing: str) -> None:
    env = app_env()
    del env[missing]

    with pytest.raises(ConfigError, match=missing):
        create_app(env)


def test_nfr03_unknown_route_does_not_reveal_auth(anon_client: TestClient) -> None:
    assert anon_client.get(f"/nothing/{uuid.uuid4()}").status_code == 404
