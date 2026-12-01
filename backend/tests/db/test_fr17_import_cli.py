"""FR-17: the `import` command, run against the test's rolled-back connection."""

from collections.abc import Callable
from pathlib import Path

import pytest
from sqlalchemy import Connection, func, select
from sqlalchemy.orm import Session

from dbfixtures import savepoint_session
from learn_backend.models import Card, CardType, Lesson, Topic
from learn_backend.seeding.__main__ import main
from seedhelpers import BUDGET_CARD, FIXTURES, TOKEN_UNIT_MCQ, TOKEN_UNIT_RECALL, VALID, edited_copy

ENV = {"DATABASE_URL": "test"}


@pytest.fixture
def connect(connection: Connection) -> Callable[[str], Callable[[], Session]]:
    def _connect(database_url: str) -> Callable[[], Session]:
        assert database_url == "test"
        return lambda: savepoint_session(connection)

    return _connect


def _counts(session: Session) -> tuple[int, ...]:
    return tuple(
        session.scalar(select(func.count()).select_from(model)) or 0
        for model in (Topic, Lesson, Card)
    )


def _run(
    capsys: pytest.CaptureFixture[str], argv: list[str], connect: Callable[[str], object]
) -> tuple[int, str]:
    code = main(argv, env=ENV, connect=connect)
    captured = capsys.readouterr()
    return code, captured.out + captured.err


def test_fr17_import_commits(
    capsys: pytest.CaptureFixture[str], connect: Callable[[str], object], db_session: Session
) -> None:
    code, out = _run(capsys, ["import", str(VALID)], connect)

    assert code == 0, out
    assert "lessons: 3 created" in out
    assert _counts(db_session) == (1, 3, 10)


def test_fr17_a_type_change_aborts_the_whole_import(
    capsys: pytest.CaptureFixture[str],
    connect: Callable[[str], object],
    db_session: Session,
    tmp_path: Path,
) -> None:
    assert _run(capsys, ["import", str(VALID)], connect)[0] == 0
    edited = edited_copy(
        tmp_path,
        {
            "01-tokens.md": [
                ("title: Tokens", "title: Tokens 101"),
                (TOKEN_UNIT_RECALL, TOKEN_UNIT_MCQ),
            ]
        },
    )

    code, out = _run(capsys, ["import", str(edited)], connect)

    assert code == 1
    assert "fixture/tokens/token-unit" in out and "type" in out
    db_session.expire_all()
    lesson = db_session.scalar(select(Lesson).where(Lesson.seed_key == "fixture/tokens"))
    card = db_session.scalar(select(Card).where(Card.seed_key == "fixture/tokens/token-unit"))
    assert lesson is not None and card is not None
    assert lesson.title == "Tokens"
    assert card.type == CardType.recall


def test_fr17_validation_failure_writes_nothing(
    capsys: pytest.CaptureFixture[str], connect: Callable[[str], object], db_session: Session
) -> None:
    folder = str(FIXTURES / "malformed-card")
    before = _counts(db_session)
    check_code, check_out = _run(capsys, ["check", folder], connect)

    code, out = _run(capsys, ["import", folder], connect)

    assert (code, check_code) == (1, 1)
    assert out == check_out
    assert _counts(db_session) == before


def test_fr17_dry_run_writes_nothing(
    capsys: pytest.CaptureFixture[str], connect: Callable[[str], object], db_session: Session
) -> None:
    assert _counts(db_session) == (0, 0, 0)

    code, out = _run(capsys, ["import", str(VALID), "--dry-run"], connect)

    assert code == 0
    assert out.startswith("dry run: nothing written")
    assert "topics: 1 created" in out
    assert "lessons: 3 created" in out
    assert "cards: 10 created" in out
    db_session.expire_all()
    assert _counts(db_session) == (0, 0, 0)


def test_fr17_removed_rows_do_not_fail_the_import(
    capsys: pytest.CaptureFixture[str], connect: Callable[[str], object], tmp_path: Path
) -> None:
    assert _run(capsys, ["import", str(VALID)], connect)[0] == 0
    edited = edited_copy(tmp_path, {"02-context.md": [(BUDGET_CARD, "\n")]})

    code, out = _run(capsys, ["import", str(edited)], connect)

    assert code == 0, out
    assert "not in seed: fixture/context/budget" in out


@pytest.mark.parametrize(("folder", "expected"), [("does-not-exist", 2), ("no-manifest", 1)])
def test_fr17_import_usage_errors(
    capsys: pytest.CaptureFixture[str], db_session: Session, folder: str, expected: int
) -> None:
    def never(database_url: str) -> object:
        raise AssertionError("connect must not be called")

    path = str(FIXTURES / folder)
    code, out = _run(capsys, ["import", path], never)

    assert code == expected
    assert path in out
    assert _counts(db_session) == (0, 0, 0)
