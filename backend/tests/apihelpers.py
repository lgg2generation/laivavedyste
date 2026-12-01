"""Constants and helpers for tests/api (import as `from apihelpers import ...`)."""

import os

from learn_backend.auth import hash_token

# CI-only token; its hash is also in the `Backend tests` job env. Not a secret.
TEST_TOKEN = "ci-only-test-token-not-a-secret"
AUTH = {"Authorization": f"Bearer {TEST_TOKEN}"}


def app_env(**overrides: str) -> dict[str, str]:
    env = {
        "DATABASE_URL": os.environ.get("DATABASE_URL", "postgresql+psycopg://unused@localhost/x"),
        "API_TOKENS": f"ci:{hash_token(TEST_TOKEN)}",
    }
    env.update(overrides)
    return env
