"""FR-13: the worker runs on an interval, stops on a bad key, and reports runs by exit code."""

import re
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path

import pytest

from learn_backend.llm import ProviderFatal
from learn_backend.worker import (
    EXIT_FATAL,
    EXIT_LOCKED,
    EXIT_OK,
    EXIT_USAGE,
    SCHEMA_HEAD,
    Deps,
    main,
    run_loop,
    wait_for_schema,
)

VERSIONS = Path(__file__).resolve().parents[2] / "alembic" / "versions"
ENV = {
    "DATABASE_URL": "postgresql+psycopg://learn:pw@db:5432/learn",
    "ANTHROPIC_API_KEY": "-".join(["fake", "key"]),
    "LLM_MODEL_SCORE": "score-model",
    "LLM_MODEL_DRAFT": "draft-model",
}


class Runs:
    def __init__(self, *outcomes: object) -> None:
        self.outcomes = list(outcomes)
        self.calls = 0

    def __call__(self) -> object:
        self.calls += 1
        outcome = self.outcomes.pop(0) if self.outcomes else None
        if isinstance(outcome, BaseException):
            raise outcome
        return outcome


def test_fr13_the_loop_runs_every_interval() -> None:
    run = Runs(None, RuntimeError("boom"), None)
    sleeps: list[float] = []

    run_loop(run, sleeps.append, interval_s=21600, iterations=3)

    assert run.calls == 3
    assert sleeps == [21600, 21600]


def test_fr13_a_bad_key_stops_the_loop() -> None:
    run = Runs(ProviderFatal("401"))
    sleeps: list[float] = []

    with pytest.raises(ProviderFatal):
        run_loop(run, sleeps.append, interval_s=21600, iterations=3)

    assert run.calls == 1
    assert sleeps == []


def test_fr13_schema_head_matches_the_migrations() -> None:
    revisions, parents = set(), set()
    for path in VERSIONS.glob("*.py"):
        text = path.read_text()
        revisions.add(re.search(r'^revision: str = "([^"]+)"', text, re.M).group(1))  # type: ignore[union-attr]
        parent = re.search(r'^down_revision: str \| None = "([^"]+)"', text, re.M)
        if parent:
            parents.add(parent.group(1))

    assert revisions - parents == {SCHEMA_HEAD}


class Clock:
    def __init__(self) -> None:
        self.now = 0.0

    def __call__(self) -> float:
        return self.now

    def sleep(self, seconds: float) -> None:
        self.now += seconds


def test_fr13_wait_for_schema_polls_until_head() -> None:
    answers = iter([None, "0003", SCHEMA_HEAD])
    clock = Clock()

    assert wait_for_schema(lambda: next(answers), sleep=clock.sleep, clock=clock) is True
    assert clock.now == 10


def test_fr13_wait_for_schema_gives_up_after_five_minutes() -> None:
    clock = Clock()

    def down() -> str:
        raise OSError("connection refused")

    assert wait_for_schema(down, sleep=clock.sleep, clock=clock) is False
    assert 300 <= clock.now <= 305


@dataclass
class Report:
    status: str = "finished"


def deps(run: Callable[[], object], revision: str | None = SCHEMA_HEAD) -> Deps:
    clock = Clock()
    return Deps(
        make_runner=lambda settings: run,  # type: ignore[arg-type,return-value]
        schema_revision=lambda settings: revision,
        sleep=clock.sleep,
        clock=clock,
    )


def test_fr13_run_once_exit_codes() -> None:
    assert main(["run-once"], ENV, deps(Runs(Report()))) == EXIT_OK
    assert main(["run-once"], ENV, deps(Runs(Report("budget")))) == EXIT_OK
    assert main(["run-once"], ENV, deps(Runs(Report("locked")))) == EXIT_LOCKED


def test_fr13_bad_provider_key_exits_1() -> None:
    assert main(["run-once"], ENV, deps(Runs(ProviderFatal("401")))) == EXIT_FATAL
    assert main(["loop"], ENV, deps(Runs(ProviderFatal("401")))) == EXIT_FATAL


def test_fr13_schema_not_at_head_exits_1_without_running() -> None:
    run = Runs(Report())

    assert main(["run-once"], ENV, deps(run, revision="0003")) == EXIT_FATAL
    assert run.calls == 0


def test_fr13_missing_settings_exit_1_without_running() -> None:
    run = Runs(Report())
    env = {k: v for k, v in ENV.items() if k != "LLM_MODEL_DRAFT"}

    assert main(["run-once"], env, deps(run)) == EXIT_FATAL
    assert run.calls == 0


@pytest.mark.parametrize("argv", [[], ["run"], ["loop", "extra"]])
def test_fr13_usage_errors_exit_2(argv: list[str]) -> None:
    assert main(argv, ENV, deps(Runs())) == EXIT_USAGE
