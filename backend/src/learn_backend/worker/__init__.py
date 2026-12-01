"""The news pipeline worker (FR-13) and the grader (FR-24):
`python -m learn_backend.worker run-once | loop | grade-loop`.

Same package and image as the API, separate compose services and processes. Only
the worker and the grader hold the provider key (NFR-01, NFR-02). `loop` waits until the database
schema is at this code's head (the `api` container runs the migrations), runs
once at start, then every `PIPELINE_INTERVAL_HOURS`. Each run syncs
`sources.json`, polls the due news sources (FR-20), writes last week's digest of
skipped items when due (FR-21), then processes queued items. `grade-loop` (the
`grader` service) waits for the schema the same way, then grades pending grades
one at a time, sleeping `GRADE_POLL_SECONDS` only when none is pending or a grade
failed unexpectedly.

Exit codes: 0 run finished, 1 bad configuration, bad provider key or schema not
at head, 2 usage, 3 another run holds the lock.

This module imports only the stdlib at load time, so the loop and the CLI are
unit-tested in the sandbox; database and provider code load inside `_real_runner`.
"""

import logging
import os
import sys
import time
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import TYPE_CHECKING, Any, Protocol

from learn_backend.config import ConfigError
from learn_backend.llm import ProviderFatal
from learn_backend.worker.settings import (
    GraderSettings,
    WorkerSettings,
    load_grader_settings,
    load_worker_settings,
)

if TYPE_CHECKING:
    from sqlalchemy import Connection

log = logging.getLogger("learn_backend.worker")

# The Alembic head this code expects; tests/unit/test_fr13_worker_loop.py checks it
# against backend/alembic/versions.
SCHEMA_HEAD = "0008"
SCHEMA_WAIT_S = 300.0
SCHEMA_POLL_S = 5.0

EXIT_OK, EXIT_FATAL, EXIT_USAGE, EXIT_LOCKED = 0, 1, 2, 3
USAGE = "usage: python -m learn_backend.worker run-once | loop | grade-loop"
COMMANDS = ("run-once", "loop", "grade-loop")


class _Report(Protocol):
    status: str


def acquire_run_lock(connection: "Connection") -> bool:
    from learn_backend.pipeline.lock import acquire_run_lock as acquire

    return acquire(connection)


def release_run_lock(connection: "Connection") -> None:
    from learn_backend.pipeline.lock import release_run_lock as release

    release(connection)


def run_loop(
    run: Callable[[], Any],
    sleep: Callable[[float], None],
    interval_s: float,
    iterations: int | None = None,
) -> None:
    """Run now, then every `interval_s`. A failing run is logged and the loop goes on,
    except ProviderFatal (bad key), which stops it. `iterations` bounds it for tests."""
    count = 0
    while True:
        try:
            run()
        except ProviderFatal:
            raise
        except Exception:
            log.exception("pipeline run failed; next run in %d s", int(interval_s))
        count += 1
        if iterations is not None and count >= iterations:
            return
        sleep(interval_s)


GRADE_BACKOFF_MAX_S = 60.0


def grade_loop(
    run: Callable[[], str],
    sleep: Callable[[float], None],
    poll_s: float,
    iterations: int | None = None,
) -> None:
    """Grade until stopped. Sleeps `poll_s` after `idle` (nothing pending), never after
    `graded`; after unexpected errors it backs off, doubling from `poll_s` up to 60 s,
    until a run succeeds or finds nothing. ProviderFatal (bad key) stops the loop.
    `iterations` bounds it for tests."""
    count = 0
    errors = 0
    while True:
        try:
            outcome = run()
        except ProviderFatal:
            raise
        except Exception as exc:
            errors += 1
            wait = min(GRADE_BACKOFF_MAX_S, poll_s * 2 ** (errors - 1))
            # Only the type: the message could quote an answer (FR-24).
            log.error("grade run failed: %s; retrying in %d s", type(exc).__name__, int(wait))
            sleep(wait)
        else:
            errors = 0
            if outcome != "graded":
                sleep(poll_s)
        count += 1
        if iterations is not None and count >= iterations:
            return


def wait_for_schema(
    current: Callable[[], str | None],
    sleep: Callable[[float], None] = time.sleep,
    clock: Callable[[], float] = time.monotonic,
    timeout_s: float = SCHEMA_WAIT_S,
    poll_s: float = SCHEMA_POLL_S,
) -> bool:
    """True once `current()` (the DB's Alembic revision) equals SCHEMA_HEAD."""
    deadline = clock() + timeout_s
    while True:
        try:
            if current() == SCHEMA_HEAD:
                return True
        except Exception as exc:  # database not up yet
            log.info("schema check failed (%s); retrying", type(exc).__name__)
        if clock() >= deadline:
            return False
        sleep(poll_s)


def _real_grader(settings: GraderSettings) -> Callable[[], str]:
    from sqlalchemy.orm import Session

    from learn_backend.db import make_engine
    from learn_backend.grading.run import grade_once
    from learn_backend.llm import make_provider

    engine = make_engine(settings.database_url)
    provider = make_provider(settings.llm)

    def run() -> str:
        with Session(engine, expire_on_commit=False) as session:
            return grade_once(session, provider, settings, datetime.now(UTC))

    return run


@dataclass(frozen=True)
class Deps:
    """What `main` needs from the outside world; tests inject fakes."""

    # Builds the callable that performs one locked pipeline run.
    make_runner: Callable[[WorkerSettings], Callable[[], _Report]]
    # Returns the database's Alembic revision (None when there is none yet).
    schema_revision: Callable[[Any], str | None]
    sleep: Callable[[float], None] = time.sleep
    clock: Callable[[], float] = time.monotonic
    # Builds the callable that grades one pending grade (FR-24).
    make_grader: Callable[[GraderSettings], Callable[[], str]] = _real_grader


def _real_runner(settings: WorkerSettings) -> Callable[[], _Report]:
    from sqlalchemy.orm import Session

    from learn_backend.db import make_engine
    from learn_backend.llm import make_provider
    from learn_backend.pipeline.fetch import fetch
    from learn_backend.pipeline.process import run_once
    from learn_backend.pipeline.sources_file import DEFAULT_PATH as SOURCES_PATH

    engine = make_engine(settings.database_url)
    provider = make_provider(settings.llm)

    def run() -> _Report:
        # A dedicated autocommit connection holds the session-level advisory lock, so
        # the run's own commits never touch it and closing it always frees it.
        with (
            engine.connect().execution_options(isolation_level="AUTOCOMMIT") as lock,
            Session(engine, expire_on_commit=False) as session,
        ):
            report = run_once(
                session,
                provider=provider,
                fetch=fetch,
                settings=settings.pipeline,
                now=datetime.now(UTC),
                lock_connection=lock,
                # News sources (FR-20): sync the file, then poll in feed mode.
                feed_fetch=fetch,
                sources_path=SOURCES_PATH,
            )
        log.info(
            "run %s: items=%d drafted=%d skipped=%d failed=%d retried=%d tokens=%d",
            report.status,
            report.items,
            report.drafted,
            report.skipped,
            report.failed,
            report.retried,
            report.tokens,
        )
        return report

    return run


def _real_schema_revision(settings: WorkerSettings | GraderSettings) -> str | None:
    from sqlalchemy import text

    from learn_backend.db import make_engine

    engine = make_engine(settings.database_url)
    try:
        with engine.connect() as connection:
            return connection.execute(text("SELECT version_num FROM alembic_version")).scalar()
    finally:
        engine.dispose()


REAL_DEPS = Deps(make_runner=_real_runner, schema_revision=_real_schema_revision)


def main(
    argv: Sequence[str] | None = None,
    env: Mapping[str, str] | None = None,
    deps: Deps = REAL_DEPS,
) -> int:
    args = list(sys.argv[1:] if argv is None else argv)
    if len(args) != 1 or args[0] not in COMMANDS:
        print(USAGE, file=sys.stderr)
        return EXIT_USAGE
    environment = os.environ if env is None else env
    if args[0] == "grade-loop":
        return _grade_main(environment, deps)
    try:
        settings = load_worker_settings(environment)
    except ConfigError as exc:
        log.error("configuration error: %s", exc)
        return EXIT_FATAL
    if not wait_for_schema(
        lambda: deps.schema_revision(settings), sleep=deps.sleep, clock=deps.clock
    ):
        log.error("database schema is not at %s; is the api container up?", SCHEMA_HEAD)
        return EXIT_FATAL
    run = deps.make_runner(settings)
    try:
        if args[0] == "loop":
            run_loop(run, deps.sleep, settings.interval_seconds)
            return EXIT_OK
        report = run()
    except ProviderFatal:
        log.error("the provider rejected the API key; check the key in backend/.env")
        return EXIT_FATAL
    return EXIT_LOCKED if report.status == "locked" else EXIT_OK


def _grade_main(env: Mapping[str, str], deps: Deps) -> int:
    try:
        settings = load_grader_settings(env)
    except ConfigError as exc:
        log.error("configuration error: %s", exc)
        return EXIT_FATAL
    if not wait_for_schema(
        lambda: deps.schema_revision(settings), sleep=deps.sleep, clock=deps.clock
    ):
        log.error("database schema is not at %s; is the api container up?", SCHEMA_HEAD)
        return EXIT_FATAL
    run = deps.make_grader(settings)
    try:
        grade_loop(run, deps.sleep, settings.poll_seconds)
    except ProviderFatal:
        log.error("the provider rejected the API key; check the key in backend/.env")
        return EXIT_FATAL
    return EXIT_OK
