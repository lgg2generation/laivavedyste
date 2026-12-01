"""FR-17: the seeding CLI (`check`, and the parts of `import` that need no database)."""

import os
import subprocess
import sys
from pathlib import Path

import pytest

from learn_backend.seeding.__main__ import main

FIXTURES = Path(__file__).parent / "fixtures" / "seed"
SRC = Path(__file__).resolve().parents[2] / "src"


def _run(capsys: pytest.CaptureFixture[str], argv: list[str], **kwargs: object) -> tuple[int, str]:
    code = main(argv, **kwargs)  # type: ignore[arg-type]
    captured = capsys.readouterr()
    return code, captured.out + captured.err


def test_fr17_check_valid_fixture(capsys: pytest.CaptureFixture[str]) -> None:
    code, out = _run(capsys, ["check", str(FIXTURES / "valid")])

    assert code == 0
    assert out.strip() == "ok: 1 topic, 3 lessons, 10 cards"


def test_fr17_check_reports_errors_one_per_line(capsys: pytest.CaptureFixture[str]) -> None:
    folder = FIXTURES / "malformed-card"
    code, out = _run(capsys, ["check", str(folder)])

    assert code == 1
    lines = out.strip().splitlines()
    assert len(lines) == 2
    assert lines[0].startswith(f"{folder}/02-context.md:31: card cost-growth: answer")
    assert lines[1].startswith(f"{folder}/02-context.md:40: card budget: answer")


def test_fr17_github_annotation_output(capsys: pytest.CaptureFixture[str]) -> None:
    folder = FIXTURES / "malformed-card"
    code, out = _run(capsys, ["check", str(folder), "--format", "github"])

    assert code == 1
    first = out.splitlines()[0]
    assert first.startswith(f"::error file={folder}/02-context.md,line=31::")
    assert "card cost-growth: answer" in first


def test_fr17_github_annotation_escapes_property_values(
    capsys: pytest.CaptureFixture[str], tmp_path: Path
) -> None:
    folder = tmp_path / "a,b"
    folder.mkdir()
    code, out = _run(capsys, ["check", str(folder), "--format", "github"])

    assert code == 1
    assert out.startswith(f"::error file={tmp_path}/a%2Cb/seed.json,line=0::")


@pytest.mark.parametrize("command", ["check", "import"])
def test_fr17_usage_errors_missing_directory(
    capsys: pytest.CaptureFixture[str], command: str
) -> None:
    missing = str(FIXTURES / "does-not-exist")
    code, out = _run(capsys, [command, missing], env={}, connect=_never_connect)

    assert code == 2
    assert missing in out


@pytest.mark.parametrize("command", ["check", "import"])
def test_fr17_usage_errors_missing_manifest(
    capsys: pytest.CaptureFixture[str], command: str
) -> None:
    folder = FIXTURES / "no-manifest"
    code, out = _run(capsys, [command, str(folder)], env={}, connect=_never_connect)

    assert code == 1
    assert out.startswith(f"{folder}/seed.json:0:")


@pytest.mark.parametrize(
    "argv", [[], ["check"], ["frobnicate", "x"], ["check", "x", "--format", "xml"]]
)
def test_fr17_usage_errors_bad_arguments(
    capsys: pytest.CaptureFixture[str], argv: list[str]
) -> None:
    code, _ = _run(capsys, argv)

    assert code == 2


def _never_connect(database_url: str) -> object:
    raise AssertionError("connect must not be called")


def test_fr17_seeding_check_needs_only_the_stdlib() -> None:
    code = (
        "import sys; sys.path.insert(0, sys.argv[1]); "
        "import learn_backend.seeding.format, learn_backend.seeding.__main__; "
        "bad = sorted(m for m in ('sqlalchemy', 'fastapi', 'pydantic', 'psycopg') "
        "if m in sys.modules); "
        "print(bad); sys.exit(1 if bad else 0)"
    )
    result = subprocess.run(
        [sys.executable, "-I", "-c", code, str(SRC)],
        capture_output=True,
        text=True,
        check=False,
        env={**os.environ, "PYTHONPATH": str(SRC)},
    )

    assert result.returncode == 0, result.stdout + result.stderr


def test_fr17_missing_database_configuration(capsys: pytest.CaptureFixture[str]) -> None:
    calls: list[str] = []

    def spy(database_url: str) -> object:
        calls.append(database_url)
        raise AssertionError("connect must not be called")

    for env in ({}, {"DATABASE_URL": "  "}):
        code, out = _run(capsys, ["import", str(FIXTURES / "valid")], env=env, connect=spy)

        assert code == 2
        assert "DATABASE_URL" in out
    assert calls == []
