"""FR-01: SESSION_MAX_REVIEWS sets the per-day review limit (load_settings half of
"Review limit is configurable")."""

from pathlib import Path

import pytest

from learn_backend.config import DEFAULT_SESSION_MAX_REVIEWS, ConfigError, load_settings

BASE_ENV = {
    "DATABASE_URL": "postgresql+psycopg://learn:pw@db:5432/learn",
    "API_TOKENS": f"pixel8:{'a' * 64}",
}


def test_fr01_review_limit_defaults_to_20_when_unset() -> None:
    assert DEFAULT_SESSION_MAX_REVIEWS == 20
    assert load_settings(BASE_ENV).session_max_reviews == 20


@pytest.mark.parametrize("value", ["", "   "])
def test_fr01_review_limit_defaults_to_20_when_empty(value: str) -> None:
    assert load_settings({**BASE_ENV, "SESSION_MAX_REVIEWS": value}).session_max_reviews == 20


@pytest.mark.parametrize(("value", "expected"), [("1", 1), ("5", 5), ("200", 200), (" 30 ", 30)])
def test_fr01_review_limit_is_configurable(value: str, expected: int) -> None:
    settings = load_settings({**BASE_ENV, "SESSION_MAX_REVIEWS": value})

    assert settings.session_max_reviews == expected


@pytest.mark.parametrize("value", ["0", "201", "abc", "-5", "2.5", "1e2", "\u0665"])
def test_fr01_bad_review_limit_stops_startup(value: str) -> None:
    with pytest.raises(ConfigError) as excinfo:
        load_settings({**BASE_ENV, "SESSION_MAX_REVIEWS": value})

    message = str(excinfo.value)
    assert "SESSION_MAX_REVIEWS" in message
    if len(value) > 1:  # "0" is a substring of the allowed range "1-200"
        assert value not in message


def test_fr01_compose_passes_the_review_limit() -> None:
    compose = (Path(__file__).resolve().parents[2] / "docker-compose.yml").read_text()

    assert "SESSION_MAX_REVIEWS: ${SESSION_MAX_REVIEWS:-20}" in compose
