#!/usr/bin/env python3
"""Turn pytest failures into GitHub `::error::` annotations (stdlib only).

    junit_annotations.py junit.xml [--prefix backend/]
        one annotation per failed or errored test case; exit 1 if any, 0 if none,
        2 if the report is missing or unreadable
    junit_annotations.py --log step.log --title "Alembic"
        one annotation holding the last lines of a log; exit 1

Annotations are what `scripts/ci-status.sh` can read without auth, so every
failure must end up as one. Escaping follows the workflow-command rules:
`%`, CR and LF everywhere, plus `:` and `,` in property values.
"""

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

_LOCATION_RE = re.compile(r"(?:^|[\s/])(tests/[\w./-]+\.py):(\d+):")
MAX_MESSAGE = 3000
LOG_TAIL_LINES = 40


def escape_data(value: str) -> str:
    return value.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def escape_property(value: str) -> str:
    return escape_data(value).replace(":", "%3A").replace(",", "%2C")


def _command(message: str, **props: str) -> str:
    rendered = ",".join(f"{key}={escape_property(val)}" for key, val in props.items() if val)
    head = f"::error {rendered}" if rendered else "::error"
    return f"{head}::{escape_data(message)}"


def _location(case: ET.Element, text: str) -> tuple[str, str]:
    matches = _LOCATION_RE.findall(text)
    if matches:
        return matches[-1]
    path = case.get("file", "")
    line = case.get("line", "")
    if line.isdigit():
        line = str(int(line) + 1)
    return path, line


def _message(problem: ET.Element) -> str:
    head = (problem.get("message") or "").strip()
    body = (problem.text or "").strip()
    tail = "\n".join(body.splitlines()[-25:])
    message = f"{head}\n{tail}" if head and tail and head not in tail else (tail or head)
    if len(message) > MAX_MESSAGE:
        message = "…" + message[-MAX_MESSAGE:]
    return message or "test failed"


def annotations(xml_text: str, prefix: str = "") -> list[str]:
    """Return one `::error` line per failed or errored test case in a JUnit report."""
    root = ET.fromstring(xml_text)
    lines = []
    for case in root.iter("testcase"):
        for problem in list(case):
            if problem.tag not in ("failure", "error"):
                continue
            text = f"{problem.get('message') or ''}\n{problem.text or ''}"
            path, line = _location(case, text)
            lines.append(
                _command(
                    _message(problem),
                    file=f"{prefix}{path}" if path else "",
                    line=line,
                    title=case.get("name", "test"),
                )
            )
            break
    return lines


def log_annotation(log_text: str, title: str, lines: int = LOG_TAIL_LINES) -> str:
    tail = "\n".join(log_text.rstrip().splitlines()[-lines:])
    return _command(tail or "(empty log)", title=title)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", nargs="?", help="JUnit XML written by pytest --junitxml")
    parser.add_argument("--prefix", default="", help="path prefix from repo root, e.g. backend/")
    parser.add_argument("--log", help="annotate the tail of this log instead")
    parser.add_argument("--title", default="CI step failed")
    args = parser.parse_args(argv)

    if args.log:
        try:
            text = Path(args.log).read_text(errors="replace")
        except OSError as exc:
            text = f"could not read {args.log}: {exc.strerror}"
        print(log_annotation(text, args.title))
        return 1

    if not args.report:
        parser.error("give a JUnit report or --log")
    try:
        lines = annotations(Path(args.report).read_text(), prefix=args.prefix)
    except (OSError, ET.ParseError) as exc:
        print(_command(f"no readable JUnit report at {args.report}: {exc}", title="pytest"))
        return 2
    for line in lines:
        print(line)
    return 1 if lines else 0


if __name__ == "__main__":
    sys.exit(main())
