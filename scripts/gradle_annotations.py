#!/usr/bin/env python3
"""Turn a Gradle build log into GitHub Actions ``::error`` annotations (NFR-05).

Reports, in this order: Kotlin compiler errors (``e: file:///...:12:5 msg``),
failing tests (``Class > method FAILED`` plus the first indented exception
line) and each ``* What went wrong:`` block. Paths are made relative to the
workspace so annotations point at repository files.

Usage: gradle_annotations.py <build.log> [workspace]
(workspace defaults to $GITHUB_WORKSPACE, then the current directory).
Stdlib only.
"""

from __future__ import annotations

import os
import re
import sys

_ANSI = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
_KOTLIN_ERROR = re.compile(
    r"^e: (?:file://)?(?P<path>[^\s:][^:]*?\.kts?):(?P<line>\d+)(?::(?P<col>\d+))? (?P<msg>.+)$"
)
_KOTLIN_ERROR_NO_FILE = re.compile(r"^e: (?P<msg>.+)$")
_TEST_FAILED = re.compile(r"^(?P<name>\S.* > .+?) FAILED$")
_WHAT_WENT_WRONG = "* What went wrong:"


def _escape_data(text: str) -> str:
    return text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def _escape_property(text: str) -> str:
    return _escape_data(text).replace(":", "%3A").replace(",", "%2C")


def _strip_workspace(text: str, workspace: str) -> str:
    ws = workspace.rstrip("/")
    if not ws:
        return text
    return text.replace(f"file://{ws}/", "").replace(f"{ws}/", "")


def annotations(log: str, workspace: str) -> list[str]:
    """Return the ``::error`` lines for every failure found in ``log``."""
    lines = [_ANSI.sub("", line).rstrip("\r") for line in log.splitlines()]
    compile_errors: list[str] = []
    test_failures: list[str] = []
    gradle_failures: list[str] = []

    i = 0
    while i < len(lines):
        line = lines[i]

        match = _KOTLIN_ERROR.match(line)
        if match:
            path = _strip_workspace(match["path"], workspace)
            props = f"file={_escape_property(path)},line={match['line']}"
            if match["col"]:
                props += f",col={match['col']}"
            msg = _strip_workspace(match["msg"], workspace)
            compile_errors.append(f"::error {props}::{_escape_data(msg)}")
            i += 1
            continue

        match = _KOTLIN_ERROR_NO_FILE.match(line)
        if match:
            msg = _strip_workspace(match["msg"], workspace)
            compile_errors.append(f"::error title=Kotlin error::{_escape_data(msg)}")
            i += 1
            continue

        match = _TEST_FAILED.match(line)
        if match:
            detail = ""
            j = i + 1
            while j < len(lines) and lines[j].startswith((" ", "\t")):
                candidate = lines[j].strip()
                if candidate and not candidate.startswith("at "):
                    detail = candidate
                    break
                j += 1
            msg = match["name"] + (f": {detail}" if detail else " failed")
            msg = _strip_workspace(msg, workspace)
            test_failures.append(f"::error title=Test failed::{_escape_data(msg)}")
            i += 1
            continue

        if line.strip() == _WHAT_WENT_WRONG:
            block: list[str] = []
            j = i + 1
            while j < len(lines) and lines[j].strip() and not lines[j].startswith("* "):
                block.append(lines[j])
                j += 1
            if block:
                msg = _strip_workspace("\n".join(block), workspace)
                gradle_failures.append(f"::error title=Gradle failure::{_escape_data(msg)}")
            i = j
            continue

        i += 1

    seen: set[str] = set()
    result: list[str] = []
    for entry in compile_errors + test_failures + gradle_failures:
        if entry not in seen:
            seen.add(entry)
            result.append(entry)
    return result


def main(argv: list[str]) -> int:
    if len(argv) < 2:
        print("usage: gradle_annotations.py <build.log> [workspace]", file=sys.stderr)
        return 2
    workspace = argv[2] if len(argv) > 2 else os.environ.get("GITHUB_WORKSPACE", os.getcwd())
    with open(argv[1], encoding="utf-8", errors="replace") as handle:
        found = annotations(handle.read(), workspace)
    for entry in found:
        print(entry)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
