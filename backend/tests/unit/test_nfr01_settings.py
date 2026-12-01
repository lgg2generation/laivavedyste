"""NFR-01 / SEC-02: the worker needs the provider key and model names, and never echoes them."""

import pytest

from learn_backend.config import ConfigError
from learn_backend.llm.settings import load_llm_settings
from learn_backend.worker.settings import load_worker_settings

# Built at runtime, and not shaped like a real key (SEC-02).
FAKE_KEY = "-".join(["fake", "provider", "key", "for", "tests"])
GOOD_ENV = {
    "DATABASE_URL": "postgresql+psycopg://learn:s3cret-pw@db:5432/learn",
    "ANTHROPIC_API_KEY": FAKE_KEY,
    "LLM_MODEL_SCORE": "score-model-under-test",
    "LLM_MODEL_DRAFT": "draft-model-under-test",
}


def test_nfr01_llm_settings_load() -> None:
    settings = load_llm_settings(GOOD_ENV, ("score", "draft"))

    assert settings.provider == "claude"
    assert settings.api_key == FAKE_KEY
    assert (settings.model_score, settings.model_draft) == (
        "score-model-under-test",
        "draft-model-under-test",
    )


def test_sec02_settings_repr_hides_the_key_and_database_url() -> None:
    text = repr(load_worker_settings(GOOD_ENV))

    assert FAKE_KEY not in text
    assert "s3cret-pw" not in text


@pytest.mark.parametrize(
    ("variable", "value"),
    [
        ("ANTHROPIC_API_KEY", None),
        ("ANTHROPIC_API_KEY", ""),
        ("ANTHROPIC_API_KEY", "   "),
        ("LLM_MODEL_SCORE", None),
        ("LLM_MODEL_DRAFT", None),
        ("LLM_PROVIDER", "openai"),
        ("DATABASE_URL", None),
    ],
)
def test_nfr01_worker_settings_need_the_key_and_model_names(
    variable: str, value: str | None
) -> None:
    env = dict(GOOD_ENV)
    if value is None:
        env.pop(variable)
    else:
        env[variable] = value

    with pytest.raises(ConfigError) as raised:
        load_worker_settings(env)

    message = str(raised.value)
    assert variable in message
    for secret in (FAKE_KEY, "s3cret-pw", "openai"):
        assert secret not in message


def test_nfr01_provider_claude_is_accepted_explicitly() -> None:
    env = {**GOOD_ENV, "LLM_PROVIDER": "claude"}
    assert load_llm_settings(env, ("score", "draft")).provider == "claude"


def test_nfr01_each_process_needs_only_its_own_model_variables() -> None:
    env = {"ANTHROPIC_API_KEY": FAKE_KEY, "LLM_MODEL_GRADE": "grade-model-under-test"}

    settings = load_llm_settings(env, ("grade",))

    assert (settings.model_score, settings.model_draft, settings.model_grade) == (
        None,
        None,
        "grade-model-under-test",
    )
    assert settings.models == {"grade": "grade-model-under-test"}
    assert load_llm_settings(GOOD_ENV, ("score", "draft")).model_grade is None


@pytest.mark.parametrize(
    "env", [{"ANTHROPIC_API_KEY": FAKE_KEY}, {**GOOD_ENV, "LLM_MODEL_GRADE": " "}]
)
def test_nfr01_the_grade_role_needs_its_model_variable(env: dict[str, str]) -> None:
    with pytest.raises(ConfigError) as raised:
        load_llm_settings(env, ("grade",))

    assert "LLM_MODEL_GRADE" in str(raised.value)
    assert FAKE_KEY not in str(raised.value)
