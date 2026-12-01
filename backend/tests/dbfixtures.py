"""Shared DB fixtures for tests/db and tests/api (imported by their conftest.py).

Every test runs inside one outer transaction on a single connection; the
session joins it with savepoints and everything is rolled back afterwards,
so tests never see each other's rows. Needs DATABASE_URL pointing at a
database migrated to head (CI runs `alembic upgrade head` first).
"""

import os
from collections.abc import Callable, Iterator

import pytest
from sqlalchemy import Connection, Engine, create_engine
from sqlalchemy.orm import Session


@pytest.fixture(scope="session")
def engine() -> Iterator[Engine]:
    url = os.environ.get("DATABASE_URL", "").strip()
    if not url:
        pytest.fail("DATABASE_URL must point at a migrated Postgres for tests/db and tests/api")
    engine = create_engine(url)
    yield engine
    engine.dispose()


@pytest.fixture
def connection(engine: Engine) -> Iterator[Connection]:
    with engine.connect() as conn:
        outer = conn.begin()
        try:
            yield conn
        finally:
            outer.rollback()


def savepoint_session(connection: Connection) -> Session:
    """A session inside the test's outer transaction; close() drops anything uncommitted."""
    return Session(
        bind=connection, join_transaction_mode="create_savepoint", expire_on_commit=False
    )


@pytest.fixture
def db_session(connection: Connection) -> Iterator[Session]:
    session = savepoint_session(connection)
    try:
        yield session
    finally:
        session.close()


def session_override(connection: Connection) -> Callable[[], Iterator[Session]]:
    """`get_session` override: a fresh session per request on the test's connection,
    so a route that forgets to commit loses its writes, as it would in production."""

    def _session() -> Iterator[Session]:
        session = savepoint_session(connection)
        try:
            yield session
        finally:
            session.close()

    return _session
