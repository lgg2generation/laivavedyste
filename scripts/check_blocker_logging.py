#!/usr/bin/env python3
"""FR-09 guard: no logging in learnApp's blocker code. Stdlib only.

The accessibility service reads the foreground package and the address bar of
Chrome and Samsung Internet; nothing it reads may be stored, logged or sent.
This check fails when a Kotlin file under any ``blocker/`` folder of the
scanned tree calls ``Log.<level>(``, ``println(`` / ``print(`` (also as
``System.out.println(``) or ``printStackTrace(`` outside a comment or string, and when the tree has no ``blocker/`` folder at all (a rename must not
switch the check off).

Usage: check_blocker_logging.py [src_dir]   (default learnApp/src)
Prints ``::error`` annotations and exits 1 on any finding or a missing folder.
"""

from __future__ import annotations

import pathlib
import re
import sys

DEFAULT_SRC = "learnApp/src"

_PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    ("Log.", re.compile(r"(?<!\w)Log\s*\.\s*\w+\s*\(")),
    ("println", re.compile(r"(?<!\w)println\s*\(")),
    ("print", re.compile(r"(?<!\w)print\s*\(")),
    ("printStackTrace", re.compile(r"(?<!\w)printStackTrace\s*\(")),
]


def mask(source: str) -> str:
    """Blank out comments, string and char literal contents, keeping newlines and quotes."""
    out: list[str] = []
    i, n = 0, len(source)
    while i < n:
        c = source[i]
        if c == "'":
            # A char literal: 'x', '\'', '\u0041'; its content cannot start a string.
            j = i + 1
            while j < n and source[j] != "'" and source[j] != "\n":
                j += 2 if source[j] == "\\" else 1
            out.append("'" + " " * max(0, j - i - 1) + (source[j] if j < n else ""))
            i = j + 1
        elif c == '"':
            j = i + 1
            while j < n and source[j] != '"' and source[j] != "\n":
                j += 2 if source[j] == "\\" else 1
            out.append('"' + " " * (j - i - 1) + (source[j] if j < n else ""))
            i = j + 1
        elif source.startswith("//", i):
            j = source.find("\n", i)
            j = n if j < 0 else j
            i = j
        elif source.startswith("/*", i):
            j = source.find("*/", i + 2)
            j = n if j < 0 else j + 2
            out.append("".join("\n" if ch == "\n" else " " for ch in source[i:j]))
            i = j
        else:
            out.append(c)
            i += 1
    return "".join(out)


def find_logging(source: str) -> list[tuple[int, str]]:
    """Return ``(line, call)`` for each logging call outside comments, sorted."""
    found: list[tuple[int, str]] = []
    for number, line in enumerate(mask(source).splitlines(), start=1):
        for word, pattern in _PATTERNS:
            if pattern.search(line):
                found.append((number, word))
    return sorted(found)


def blocker_files(src: pathlib.Path) -> tuple[list[pathlib.Path], int]:
    """Kotlin files under ``blocker/`` folders, and how many such folders exist."""
    folders = [p for p in src.rglob("blocker") if p.is_dir()]
    files = sorted({f for folder in folders for f in folder.rglob("*.kt") if f.is_file()})
    return files, len(folders)


def main(argv: list[str]) -> int:
    src = pathlib.Path(argv[0] if argv else DEFAULT_SRC)
    if not src.is_dir():
        print(f"::error title=Blocker logging check::folder {src} does not exist (FR-09)")
        return 1
    files, folders = blocker_files(src)
    if folders == 0:
        print(f"::error title=Blocker logging check::no blocker/ folder under {src} (FR-09)")
        return 1
    status = 0
    for path in files:
        for line, word in find_logging(path.read_text(encoding="utf-8")):
            print(
                f"::error file={path},line={line}::{word} in blocker code: the blocker must not "
                "log what it reads (FR-09)"
            )
            status = 1
    if status == 0:
        print(f"OK: no logging in {len(files)} blocker files under {src}")
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
