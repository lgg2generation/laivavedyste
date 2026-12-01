"""NFR-01 / NFR-02: the API starts without any provider setting; only the worker needs them."""

import os
import subprocess
import sys
from pathlib import Path

from fastapi.testclient import TestClient

from apihelpers import AUTH, app_env
from learn_backend.main import create_app

SRC = Path(__file__).resolve().parents[2] / "src"


def test_nfr01_the_api_starts_without_llm_settings() -> None:
    env = app_env()
    assert not [name for name in env if name.startswith(("LLM_", "ANTHROPIC_"))]

    app = create_app(env)

    with TestClient(app, headers=AUTH) as client:
        assert client.get("/health").status_code == 200


def test_sec03_the_api_process_never_loads_the_fetcher_or_the_worker() -> None:
    """A fresh interpreter: other tests in this process may have imported them."""
    code = (
        "import sys\n"
        f"sys.path.insert(0, {str(SRC)!r})\n"
        "from learn_backend.main import create_app\n"
        "create_app({'DATABASE_URL': 'postgresql+psycopg://u@localhost/x', "
        f"'API_TOKENS': {app_env()['API_TOKENS']!r}}})\n"
        "loaded = [m for m in ('learn_backend.pipeline.fetch', 'learn_backend.pipeline.process',"
        " 'learn_backend.worker', 'learn_backend.llm.claude', 'learn_backend.grading.run')"
        " if m in sys.modules]\n"
        "print(','.join(loaded))\n"
    )
    result = subprocess.run(
        [sys.executable, "-I", "-c", code],
        capture_output=True,
        text=True,
        check=True,
        env={"PATH": os.environ.get("PATH", "")},
    )

    assert result.stdout.strip() == ""
