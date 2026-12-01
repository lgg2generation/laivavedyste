"""SEC-02 / NFR-03: configuration comes only from env and fails closed."""

import subprocess
from pathlib import Path

import pytest

from learn_backend.config import ConfigError, load_settings

REPO_ROOT = Path(__file__).resolve().parents[3]
GOOD_HASH = "a" * 64
GOOD_ENV = {
    "DATABASE_URL": "postgresql+psycopg://learn:s3cret-pw@db:5432/learn",
    "API_TOKENS": f"pixel8:{GOOD_HASH}",
}


def test_nfr03_valid_settings_load() -> None:
    settings = load_settings(GOOD_ENV)

    assert settings.database_url == GOOD_ENV["DATABASE_URL"]
    assert settings.api_tokens == {"pixel8": GOOD_HASH}


def test_sec02_settings_repr_hides_secrets() -> None:
    text = repr(load_settings(GOOD_ENV))

    assert "s3cret-pw" not in text
    assert GOOD_HASH not in text


@pytest.mark.parametrize(
    ("variable", "value"),
    [
        ("API_TOKENS", None),
        ("API_TOKENS", ""),
        ("API_TOKENS", "   "),
        ("API_TOKENS", "pixel8:nothex"),
        ("API_TOKENS", f"pixel8{GOOD_HASH}"),
        ("API_TOKENS", f":{GOOD_HASH}"),
        ("API_TOKENS", f"pixel8:{GOOD_HASH},pixel8:{'b' * 64}"),
        ("DATABASE_URL", None),
        ("DATABASE_URL", ""),
    ],
)
def test_nfr03_missing_or_malformed_configuration(variable: str, value: str | None) -> None:
    env = dict(GOOD_ENV)
    if value is None:
        del env[variable]
    else:
        env[variable] = value

    with pytest.raises(ConfigError) as excinfo:
        load_settings(env)

    message = str(excinfo.value)
    assert variable in message
    if value and value.strip():
        assert value not in message
        assert "nothex" not in message


def _check_ignore(path: str) -> int:
    return subprocess.run(
        ["git", "check-ignore", "-q", "--no-index", path],
        cwd=REPO_ROOT,
        check=False,
    ).returncode


def test_sec02_env_is_ignored() -> None:
    assert _check_ignore("backend/.env") == 0
    assert _check_ignore(".env") == 0
    assert _check_ignore("backend/.env.local") == 0
    assert _check_ignore(".env.production") == 0
    assert _check_ignore("backend/.env.example") == 1
