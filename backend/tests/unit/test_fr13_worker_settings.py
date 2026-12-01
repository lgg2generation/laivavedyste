"""FR-13: the worker's schedule and budget settings, with defaults and ranges."""

import pytest

from learn_backend.config import ConfigError
from learn_backend.worker.settings import load_worker_settings

BASE = {
    "DATABASE_URL": "postgresql+psycopg://learn:pw@db:5432/learn",
    "ANTHROPIC_API_KEY": "-".join(["fake", "key"]),
    "LLM_MODEL_SCORE": "score-model",
    "LLM_MODEL_DRAFT": "draft-model",
}


def test_fr13_worker_settings_defaults() -> None:
    settings = load_worker_settings(BASE)

    assert settings.interval_hours == 6
    assert settings.interval_seconds == 21600
    assert settings.max_items_per_run == 20
    assert settings.max_tokens_per_run == 300_000
    assert settings.max_tokens_per_day == 1_000_000


def test_fr13_worker_settings_take_valid_values() -> None:
    settings = load_worker_settings(
        {
            **BASE,
            "PIPELINE_INTERVAL_HOURS": "24",
            "PIPELINE_MAX_ITEMS_PER_RUN": "100",
            "PIPELINE_MAX_TOKENS_PER_RUN": "1000",
            "PIPELINE_MAX_TOKENS_PER_DAY": "20000000",
        }
    )

    assert settings.interval_hours == 24
    assert settings.max_items_per_run == 100
    assert settings.max_tokens_per_run == 1000
    assert settings.max_tokens_per_day == 20_000_000


@pytest.mark.parametrize(
    ("variable", "value"),
    [
        ("PIPELINE_INTERVAL_HOURS", "0"),
        ("PIPELINE_INTERVAL_HOURS", "25"),
        ("PIPELINE_INTERVAL_HOURS", "six"),
        ("PIPELINE_INTERVAL_HOURS", "+6"),
        ("PIPELINE_MAX_ITEMS_PER_RUN", "0"),
        ("PIPELINE_MAX_ITEMS_PER_RUN", "101"),
        ("PIPELINE_MAX_TOKENS_PER_RUN", "999"),
        ("PIPELINE_MAX_TOKENS_PER_DAY", "999"),
        ("PIPELINE_MAX_TOKENS_PER_DAY", "20000001"),
    ],
)
def test_fr13_worker_settings_reject_bad_values(variable: str, value: str) -> None:
    with pytest.raises(ConfigError, match=variable):
        load_worker_settings({**BASE, variable: value})


def test_fr13_empty_values_mean_the_default() -> None:
    settings = load_worker_settings({**BASE, "PIPELINE_MAX_TOKENS_PER_DAY": ""})

    assert settings.max_tokens_per_day == 1_000_000
