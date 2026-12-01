"""SEC-02: compose takes every secret from env, and .env.example lists every variable."""

import re
from pathlib import Path

BACKEND = Path(__file__).resolve().parents[2]
COMPOSE = (BACKEND / "docker-compose.yml").read_text()
EXAMPLE = (BACKEND / ".env.example").read_text()

_REFERENCE_RE = re.compile(r"\$\{([A-Za-z_][A-Za-z0-9_]*)")


def _example_names() -> set[str]:
    names = set()
    for line in EXAMPLE.splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            names.add(line.split("=", 1)[0].strip())
    return names


def test_sec02_example_lists_every_variable() -> None:
    referenced = set(_REFERENCE_RE.findall(COMPOSE))

    assert referenced >= {
        "TAILSCALE_IP",
        "POSTGRES_PASSWORD",
        "API_TOKENS",
        "ANTHROPIC_API_KEY",
        "LLM_MODEL_GRADE",
        "GRADE_MAX_TOKENS_PER_DAY",
        "GRADE_POLL_SECONDS",
    }
    assert referenced <= _example_names()


def test_sec02_compose_takes_secrets_from_env() -> None:
    for name in ("POSTGRES_PASSWORD", "API_TOKENS", "ANTHROPIC_API_KEY"):
        values = re.findall(rf"^\s*{name}\s*:\s*(.+)$", COMPOSE, re.MULTILINE)
        assert values, f"{name} is not set in compose"
        for value in values:
            assert value.strip().strip("\"'").startswith("${"), f"{name} has a literal value"

    for url in re.findall(r"postgresql\S*://[^\s\"']+", COMPOSE):
        credentials = url.split("://", 1)[1].split("@", 1)[0]
        _user, _, password = credentials.partition(":")
        assert password.startswith("${POSTGRES_PASSWORD"), "DATABASE_URL has a literal password"


def test_sec02_compose_requires_the_tailscale_address() -> None:
    ports = re.findall(r"""^\s*-\s*["']?([^"']+:8000:8000)""", COMPOSE, re.MULTILINE)

    assert ports == ["${TAILSCALE_IP:?set TAILSCALE_IP in backend/.env}:8000:8000"]


def test_sec02_only_the_worker_and_the_grader_get_the_provider_key() -> None:
    services = re.split(r"^  (\w+):\n", COMPOSE.split("\nservices:\n", 1)[1], flags=re.M)
    blocks = dict(zip(services[1::2], services[2::2], strict=True))

    assert "ANTHROPIC_API_KEY" in blocks["worker"]
    assert "ANTHROPIC_API_KEY" in blocks["grader"]
    # Each process gets only its own roles' model variables.
    assert "LLM_MODEL_GRADE" not in blocks["worker"]
    assert "LLM_MODEL_SCORE" not in blocks["grader"]
    assert "LLM_MODEL_DRAFT" not in blocks["grader"]
    for name, block in blocks.items():
        if name not in ("worker", "grader"):
            assert "ANTHROPIC" not in block, name
            assert "LLM_" not in block, name
