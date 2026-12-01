#!/usr/bin/env python3
"""FR-15 guard: learnApp never captures or stores audio. Stdlib only.

Explain-back speech is recognized by Android's on-device recognizer, which hands the
app text only. Fails when a ``.kt``, ``.kts`` or ``.xml`` file under the scanned folder
mentions ``MediaRecorder``, ``AudioRecord``, ``EXTRA_AUDIO_SOURCE`` or
``EXTRA_AUDIO_INJECT_SOURCE`` (comments included), naming the file and the word.

Usage: check_no_audio_capture.py [src_dir]   (default learnApp/src)
Prints ``::error`` annotations and exits 1 on any finding or a missing folder.
"""

from __future__ import annotations

import pathlib
import re
import sys

DEFAULT_SRC = "learnApp/src"
SUFFIXES = (".kt", ".kts", ".xml")

_WORDS: list[tuple[str, re.Pattern[str]]] = [
    (word, re.compile(re.escape(word)))
    for word in ("MediaRecorder", "AudioRecord", "EXTRA_AUDIO_SOURCE", "EXTRA_AUDIO_INJECT_SOURCE")
]


def find_audio_capture(source: str) -> list[tuple[int, str]]:
    """Return ``(line, word)`` for each forbidden word on each line, sorted."""
    found: list[tuple[int, str]] = []
    for number, line in enumerate(source.splitlines(), start=1):
        for word, pattern in _WORDS:
            if pattern.search(line):
                found.append((number, word))
    return sorted(found)


def main(argv: list[str]) -> int:
    src = pathlib.Path(argv[0] if argv else DEFAULT_SRC)
    if not src.is_dir():
        print(f"::error title=Audio capture check::folder {src} does not exist (FR-15)")
        return 1
    status = 0
    count = 0
    for path in sorted(p for p in src.rglob("*") if p.is_file() and p.suffix in SUFFIXES):
        count += 1
        try:
            text = path.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            text = path.read_text(encoding="utf-8", errors="replace")
        for line, word in find_audio_capture(text):
            print(
                f"::error file={path},line={line}::{word}: the app must not capture or store audio; "
                "speech is recognized on the device only (FR-15)"
            )
            status = 1
    if status == 0:
        print(f"OK: no audio capture in {count} files under {src}")
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
