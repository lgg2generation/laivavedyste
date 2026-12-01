"""FR-19: GET /session/today tells the app the review limit in effect."""

from datetime import UTC, datetime

from fastapi import FastAPI
from fastapi.testclient import TestClient
from sqlalchemy import Connection

from apihelpers import AUTH, app_env
from dbfixtures import session_override
from learn_backend.clock import get_now
from learn_backend.db import get_session
from learn_backend.main import create_app

NOW = datetime(2026, 12, 1, 10, 0, tzinfo=UTC)


def _max_reviews(connection: Connection, **env: str) -> object:
    app: FastAPI = create_app(app_env(**env))
    app.dependency_overrides[get_session] = session_override(connection)
    app.dependency_overrides[get_now] = lambda: NOW
    with TestClient(app, headers=AUTH) as client:
        response = client.get("/session/today", params={"tz": "UTC"})
    assert response.status_code == 200, response.text
    return response.json()["max_reviews"]


def test_fr19_session_response_gives_the_review_limit(connection: Connection) -> None:
    assert _max_reviews(connection) == 20
    assert _max_reviews(connection, SESSION_MAX_REVIEWS="5") == 5
