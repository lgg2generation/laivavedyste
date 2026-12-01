"""NFR-01 / NFR-02: the API starts without any provider setting; only the worker needs them."""

from fastapi.testclient import TestClient

from apihelpers import AUTH, app_env
from learn_backend.main import create_app


def test_nfr01_the_api_starts_without_llm_settings() -> None:
    env = app_env()
    assert not [name for name in env if name.startswith(("LLM_", "ANTHROPIC_"))]

    app = create_app(env)

    with TestClient(app, headers=AUTH) as client:
        assert client.get("/health").status_code == 200
