"""API test fixtures: each request gets its own session on the test's rolled-back connection."""

from collections.abc import Callable, Iterator
from datetime import datetime

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from sqlalchemy import Connection
from sqlalchemy.orm import Session

from apihelpers import AUTH, app_env
from dbfixtures import connection, db_session, engine, session_override
from learn_backend.clock import get_now
from learn_backend.db import get_session
from learn_backend.main import create_app

__all__ = ["connection", "db_session", "engine"]


@pytest.fixture
def app(connection: Connection, db_session: Session) -> FastAPI:
    app = create_app(app_env())
    app.dependency_overrides[get_session] = session_override(connection)
    return app


@pytest.fixture
def client(app: FastAPI) -> Iterator[TestClient]:
    with TestClient(app, headers=AUTH) as test_client:
        yield test_client


@pytest.fixture
def anon_client(app: FastAPI) -> Iterator[TestClient]:
    with TestClient(app) as test_client:
        yield test_client


@pytest.fixture
def set_now(app: FastAPI) -> Callable[[datetime], None]:
    """Set the server's "now" (`learn_backend.clock.get_now`) for the rest of the test."""

    def _set(now: datetime) -> None:
        app.dependency_overrides[get_now] = lambda: now

    return _set
