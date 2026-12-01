"""FR-13: two pipeline runs never overlap, and a failed run frees the lock."""

import pytest
from sqlalchemy import Connection, Engine
from sqlalchemy.orm import Session

from learn_backend.llm import ProviderFatal
from learn_backend.models import IngestStatus
from learn_backend.pipeline.process import PipelineSettings, run_once
from learn_backend.worker import acquire_run_lock, release_run_lock
from pipelinehelpers import NOW, FakeFetch, add_item, provider


def _run(session: Session, fake: object, lock: Connection) -> object:
    return run_once(
        session,
        provider=fake,  # type: ignore[arg-type]
        fetch=FakeFetch(),
        settings=PipelineSettings(),
        now=NOW,
        lock_connection=lock,
    )


def _lock_is_free(engine: Engine) -> bool:
    fresh = engine.connect()
    try:
        free = acquire_run_lock(fresh)
        if free:
            release_run_lock(fresh)
        return free
    finally:
        fresh.close()


def test_fr13_runs_do_not_overlap(
    engine: Engine, connection: Connection, db_session: Session
) -> None:
    item = add_item(db_session)
    fake = provider()
    other = engine.connect()
    try:
        assert acquire_run_lock(other) is True

        report = _run(db_session, fake, connection)

        assert report.status == "locked"  # type: ignore[attr-defined]
        db_session.refresh(item)
        assert item.status == IngestStatus.new
        assert fake.calls == []
        release_run_lock(other)
    finally:
        other.close()


def test_fr13_a_failed_run_releases_the_lock(
    engine: Engine, connection: Connection, db_session: Session
) -> None:
    add_item(db_session)

    with pytest.raises(ProviderFatal):
        _run(db_session, provider(ProviderFatal("401")), connection)

    assert _lock_is_free(engine)


def test_fr13_a_finished_run_releases_the_lock(
    engine: Engine, connection: Connection, db_session: Session
) -> None:
    report = _run(db_session, provider(), connection)

    assert report.status == "finished"  # type: ignore[attr-defined]
    assert _lock_is_free(engine)
