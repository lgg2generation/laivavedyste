"""API test fixtures: a TestClient whose sessions share the test's rolled-back connection."""

from collections.abc import Iterator

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from learn_backend.main import create_app
from sqlalchemy.orm import Session

from apihelpers import AUTH, app_env
from dbfixtures import connection, db_session, engine
from learn_backend.db import get_session

__all__ = ["connection", "db_session", "engine"]


@pytest.fixture
def app(db_session: Session) -> FastAPI:
    app = create_app(app_env())

    def _session() -> Iterator[Session]:
        yield db_session

    app.dependency_overrides[get_session] = _session
    return app


@pytest.fixture
def client(app: FastAPI) -> Iterator[TestClient]:
    with TestClient(app, headers=AUTH) as test_client:
        yield test_client


@pytest.fixture
def anon_client(app: FastAPI) -> Iterator[TestClient]:
    with TestClient(app) as test_client:
        yield test_client
