#!/usr/bin/env python3
"""FR-18 guard: learnApp's shared code loads no remote media. Stdlib only.

Fails when any file under the scanned folder mentions ``AsyncImage``, ``coil``
(any case, as a word such as ``coil``, ``coil3`` or ``Coil``; not inside
``recoil`` or ``coiled``), ``WebView``, or Kamel's and Compose's image loaders
``KamelImage``, ``asyncPainterResource`` or ``decodeToImageBitmap``, comments
included. Lesson Markdown is
untrusted; images and web content are shown as text until a change (#8)
deliberately adds a viewer outside ``commonMain`` or changes this guard.

Usage: check_no_remote_media.py [src_dir]   (default learnApp/src/commonMain)
Prints ``::error`` annotations and exits 1 on any finding or a missing folder.
"""

from __future__ import annotations

import pathlib
import re
import sys

DEFAULT_SRC = "learnApp/src/commonMain"

_PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    ("AsyncImage", re.compile(r"AsyncImage")),
    ("coil", re.compile(r"(?<![A-Za-z0-9_])coil\d*(?![A-Za-z_])", re.IGNORECASE)),
    ("WebView", re.compile(r"WebView")),
    ("KamelImage", re.compile(r"KamelImage")),
    ("asyncPainterResource", re.compile(r"asyncPainterResource")),
    ("decodeToImageBitmap", re.compile(r"decodeToImageBitmap")),
]


def find_media(source: str) -> list[tuple[int, str]]:
    """Return ``(line, word)`` for each forbidden word on each line, sorted."""
    found: list[tuple[int, str]] = []
    for number, line in enumerate(source.splitlines(), start=1):
        for word, pattern in _PATTERNS:
            if pattern.search(line):
                found.append((number, word))
    return sorted(found)


def main(argv: list[str]) -> int:
    src = pathlib.Path(argv[0] if argv else DEFAULT_SRC)
    if not src.is_dir():
        print(f"::error title=Remote media check::folder {src} does not exist (FR-18)")
        return 1
    status = 0
    for path in sorted(p for p in src.rglob("*") if p.is_file()):
        try:
            text = path.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            continue  # binary resources cannot hold code
        for line, word in find_media(text):
            print(
                f"::error file={path},line={line}::{word} in shared code: lesson media must not be "
                "loaded remotely (FR-18)"
            )
            status = 1
    if status == 0:
        print(f"OK: no remote image loader or web view under {src}")
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
