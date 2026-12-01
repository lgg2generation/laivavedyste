"""FR-24 / NFR-01: the grader loop, its settings and its exit codes (stdlib)."""

import pytest

from learn_backend.config import ConfigError
from learn_backend.llm import ProviderFatal
from learn_backend.worker import EXIT_FATAL, SCHEMA_HEAD, USAGE, Deps, grade_loop, main
from learn_backend.worker.settings import load_grader_settings

FAKE_KEY = "-".join(["fake", "grader", "key"])
ENV = {
    "DATABASE_URL": "postgresql+psycopg://learn:s3cret-pw@db:5432/learn",
    "ANTHROPIC_API_KEY": FAKE_KEY,
    "LLM_MODEL_GRADE": "grade-model-under-test",
}


class Runs:
    def __init__(self, *outcomes: object) -> None:
        self.outcomes = list(outcomes)
        self.calls = 0

    def __call__(self) -> str:
        self.calls += 1
        outcome = self.outcomes.pop(0) if self.outcomes else "idle"
        if isinstance(outcome, BaseException):
            raise outcome
        return str(outcome)


def test_fr24_the_grader_loop_sleeps_only_when_idle_or_after_an_error() -> None:
    run = Runs("graded", "idle", RuntimeError("boom"), "idle")
    sleeps: list[float] = []

    grade_loop(run, sleeps.append, poll_s=1, iterations=4)

    assert run.calls == 4
    assert sleeps == [1, 1, 1]


def test_fr24_the_grader_loop_backs_off_on_consecutive_errors() -> None:
    boom = RuntimeError("boom")
    run = Runs(*([boom] * 8), "idle", boom, "graded", boom)
    sleeps: list[float] = []

    grade_loop(run, sleeps.append, poll_s=1, iterations=12)

    # 1, 2, 4 ... capped at 60; reset by idle (sleeps 1) and by graded (no sleep).
    assert sleeps == [1, 2, 4, 8, 16, 32, 60, 60, 1, 1, 1]


def test_fr24_a_bad_key_stops_the_grader_loop() -> None:
    run = Runs(ProviderFatal("401"))
    sleeps: list[float] = []

    with pytest.raises(ProviderFatal):
        grade_loop(run, sleeps.append, poll_s=1, iterations=4)

    assert run.calls == 1
    assert sleeps == []


def _deps(run: Runs, revision: str | None = SCHEMA_HEAD) -> Deps:
    def unused(settings: object) -> object:
        raise AssertionError("the pipeline runner must not be built for grade-loop")

    return Deps(
        make_runner=unused,  # type: ignore[arg-type]
        schema_revision=lambda settings: revision,
        sleep=lambda seconds: None,
        clock=lambda: 0.0,
        make_grader=lambda settings: run,
    )


def test_fr24_a_bad_key_makes_the_grader_exit_1() -> None:
    run = Runs(ProviderFatal("401"))

    assert main(["grade-loop"], ENV, _deps(run)) == EXIT_FATAL
    assert run.calls == 1


def test_fr24_the_grader_needs_its_settings_before_running() -> None:
    run = Runs()
    env = {k: v for k, v in ENV.items() if k != "LLM_MODEL_GRADE"}

    assert main(["grade-loop"], env, _deps(run)) == EXIT_FATAL
    assert run.calls == 0


def test_fr24_grade_loop_is_in_the_usage() -> None:
    assert "grade-loop" in USAGE


def test_fr24_grader_settings_defaults() -> None:
    settings = load_grader_settings(ENV)

    assert settings.poll_seconds == 1
    assert settings.max_tokens_per_day == 200_000
    assert settings.llm.model_grade == "grade-model-under-test"
    assert FAKE_KEY not in repr(settings)
    assert "s3cret-pw" not in repr(settings)


@pytest.mark.parametrize(
    ("variable", "value"),
    [
        ("GRADE_POLL_SECONDS", "0"),
        ("GRADE_POLL_SECONDS", "11"),
        ("GRADE_POLL_SECONDS", "one"),
        ("GRADE_MAX_TOKENS_PER_DAY", "999"),
        ("GRADE_MAX_TOKENS_PER_DAY", "5000001"),
        ("LLM_PROVIDER", "openai"),
        ("LLM_MODEL_GRADE", None),
        ("ANTHROPIC_API_KEY", ""),
        ("DATABASE_URL", None),
    ],
)
def test_fr24_grader_settings_errors_name_the_variable(variable: str, value: str | None) -> None:
    env = dict(ENV)
    if value is None:
        env.pop(variable)
    else:
        env[variable] = value

    with pytest.raises(ConfigError) as raised:
        load_grader_settings(env)

    message = str(raised.value)
    assert variable in message
    for secret in (FAKE_KEY, "s3cret-pw", "openai"):
        assert secret not in message


def test_nfr01_the_grader_does_not_need_the_pipeline_models() -> None:
    settings = load_grader_settings(ENV)

    assert (settings.llm.model_score, settings.llm.model_draft) == (None, None)
    assert settings.llm.models == {"grade": "grade-model-under-test"}
