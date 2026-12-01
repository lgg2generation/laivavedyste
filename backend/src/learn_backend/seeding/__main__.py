"""Seeding CLI (FR-17).

    python -m learn_backend.seeding check <dir> [--format text|github]
    python -m learn_backend.seeding import <dir> [--dry-run]

Exit codes: 0 ok, 1 content or import errors, 2 usage errors. `check` imports
only the standard library; the importer (SQLAlchemy) is loaded lazily.
"""

import argparse
import os
import sys
from collections.abc import Callable, Mapping
from typing import TYPE_CHECKING

from learn_backend.seeding.format import SeedError, SeedSet, load_seed

if TYPE_CHECKING:
    from sqlalchemy.orm import Session

# connect(database_url) -> session factory; tests pass one bound to their connection.
Connect = Callable[[str], Callable[[], "Session"]]


class _Parser(argparse.ArgumentParser):
    """Raise instead of exiting, so `main` can return 2 for usage errors."""

    def error(self, message: str) -> None:  # type: ignore[override]
        raise _UsageError(f"{self.prog}: {message}")


class _UsageError(Exception):
    pass


def _parser() -> _Parser:
    parser = _Parser(prog="python -m learn_backend.seeding", description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True, parser_class=_Parser)
    check = commands.add_parser("check", help="validate a seed folder")
    check.add_argument("directory")
    check.add_argument("--format", choices=("text", "github"), default="text")
    load = commands.add_parser("import", help="validate, then import a seed folder")
    load.add_argument("directory")
    load.add_argument("--dry-run", action="store_true")
    return parser


def _escape_data(value: str) -> str:
    return value.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def _escape_property(value: str) -> str:
    return _escape_data(value).replace(":", "%3A").replace(",", "%2C")


def format_error(error: SeedError, output: str = "text") -> str:
    if output == "github":
        return (
            f"::error file={_escape_property(error.path)},line={error.line}::"
            f"{_escape_data(error.message)}"
        )
    return str(error)


def _plural(count: int, word: str) -> str:
    return f"{count} {word}" if count == 1 else f"{count} {word}s"


def summary(seed_set: SeedSet) -> str:
    return (
        f"{_plural(len(seed_set.topics), 'topic')}, {_plural(len(seed_set.lessons), 'lesson')}, "
        f"{_plural(len(seed_set.cards), 'card')}"
    )


def _validate(directory: str, output: str) -> tuple[SeedSet | None, int]:
    if not os.path.isdir(directory):
        print(f"error: seed directory {directory} does not exist")
        return None, 2
    seed_set, errors = load_seed(directory)
    for error in errors:
        print(format_error(error, output))
    if seed_set is None:
        return None, 1
    return seed_set, 0


def _check(directory: str, output: str) -> int:
    seed_set, code = _validate(directory, output)
    if seed_set is None:
        return code
    print(f"ok: {summary(seed_set)}")
    return 0


def _default_connect(database_url: str) -> Callable[[], "Session"]:
    from learn_backend.db import make_engine, make_session_factory

    return make_session_factory(make_engine(database_url))


def _import(directory: str, dry_run: bool, env: Mapping[str, str], connect: Connect | None) -> int:
    seed_set, code = _validate(directory, "text")
    if seed_set is None:
        return code
    database_url = env.get("DATABASE_URL", "").strip()
    if not database_url:
        print("error: DATABASE_URL is not set; the import needs the database URL in the env")
        return 2

    from learn_backend.seeding.importer import SeedImportError, import_seed

    factory = (connect or _default_connect)(database_url)
    with factory() as session:
        try:
            report = import_seed(session, seed_set, dry_run=dry_run)
        except SeedImportError as exc:
            session.rollback()
            print("import failed, nothing written:")
            for line in exc.report.lines():
                print(line)
            return 1
        except BaseException:
            session.rollback()
            raise
        if dry_run:
            session.rollback()
            print("dry run: nothing written")
        else:
            session.commit()
            print(f"imported {seed_set.name} from {directory}")
        for line in report.lines():
            print(line)
    return 0


def main(
    argv: list[str] | None = None,
    env: Mapping[str, str] | None = None,
    connect: Connect | None = None,
) -> int:
    try:
        args = _parser().parse_args(argv)
    except _UsageError as exc:
        print(f"error: {exc}")
        return 2
    if args.command == "check":
        return _check(args.directory, args.format)
    return _import(args.directory, args.dry_run, os.environ if env is None else env, connect)


if __name__ == "__main__":
    sys.exit(main())
