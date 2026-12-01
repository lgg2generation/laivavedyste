#!/usr/bin/env python3
"""NFR-04 checks for learnApp's Compose code. Stdlib only.

1. No hard-coded UI text: under the scanned folder, no ``Text(...)`` call has a
   string literal as a positional argument or as ``text = "..."`` (across lines,
   in any argument position), and no ``contentDescription = "..."`` literal.
   Comments are ignored.
2. ``Strings.all`` lists every string declared in ``Strings.kt``.

Usage: check_ui_literals.py [src_dir] [strings_file]
Defaults: learnApp/src/commonMain/kotlin and its text/Strings.kt.
Prints ``::error`` annotations and exits 1 on any problem, including a
missing folder or file.
"""

from __future__ import annotations

import pathlib
import re
import sys

DEFAULT_SRC = "learnApp/src/commonMain/kotlin"
DEFAULT_STRINGS = f"{DEFAULT_SRC}/lt/ekdev/learnunlock/text/Strings.kt"

_TEXT_CALL = re.compile(r"(?<![\w.])Text\s*\(")
_NAMED_TEXT_LITERAL = re.compile(r"^text\s*=\s*\"")
_CONTENT_DESCRIPTION_LITERAL = re.compile(r"(?<![\w.])contentDescription\s*=\s*\"")
_STRING_DECL = re.compile(r"(?<![\w.])(?:const\s+)?val\s+(\w+)\s*(?::\s*String\s*)?=\s*\"")
_ALL_DECL = re.compile(r"(?<![\w.])val\s+all\s*(?::[^=]*)?=\s*listOf\s*\(")


def _mask(source: str) -> str:
    """Blank out comments and string contents, keeping length, newlines and quotes.

    A string literal becomes ``"`` + filler + ``"`` so a literal is still
    recognisable by its opening quote, but nothing inside it (parens, commas,
    ``//``) can confuse the scanner.
    """
    out: list[str] = []
    i, n = 0, len(source)

    def blank(text: str) -> str:
        return "".join("\n" if c == "\n" else " " for c in text)

    while i < n:
        c = source[i]
        if source.startswith("//", i):
            end = source.find("\n", i)
            end = n if end == -1 else end
            out.append(blank(source[i:end]))
            i = end
        elif source.startswith("/*", i):
            end = source.find("*/", i + 2)
            end = n if end == -1 else end + 2
            out.append(blank(source[i:end]))
            i = end
        elif source.startswith('"""', i):
            end = source.find('"""', i + 3)
            end = n if end == -1 else end + 3
            while end < n and source[end] == '"':  # """...""""" ends at the last quote
                end += 1
            body = source[i + 1 : end - 1]
            out.append('"' + blank(body).replace(" ", "_") + '"')
            i = end
        elif c == '"':
            j = i + 1
            while j < n and source[j] not in '"\n':
                if source[j] == "\\":
                    j += 2
                    continue
                if source.startswith("${", j):
                    depth, j = 1, j + 2
                    while j < n and depth:
                        depth += {"{": 1, "}": -1}.get(source[j], 0)
                        j += 1
                    continue
                j += 1
            end = min(j + 1, n)
            out.append('"' + "_" * max(end - i - 2, 0) + ('"' if end - i >= 2 else ""))
            i = end
        elif c == "'":
            j = i + 1
            while j < n and source[j] not in "'\n":
                j += 2 if source[j] == "\\" else 1
            end = min(j + 1, n)
            out.append("'" + "_" * max(end - i - 2, 0) + ("'" if end - i >= 2 else ""))
            i = end
        else:
            out.append(c)
            i += 1
    return "".join(out)


def _top_level_args(masked: str, open_paren: int) -> list[str]:
    """Split the arguments of the call whose '(' is at ``open_paren``."""
    args: list[str] = []
    depth, start = 0, open_paren + 1
    for k in range(open_paren, len(masked)):
        c = masked[k]
        if c in "([{":
            depth += 1
        elif c in ")]}":
            depth -= 1
            if depth == 0:
                args.append(masked[start:k])
                break
        elif c == "," and depth == 1:
            args.append(masked[start:k])
            start = k + 1
    return [a.strip() for a in args if a.strip()]


def _line_of(text: str, index: int) -> int:
    return text.count("\n", 0, index) + 1


def find_literals(source: str) -> list[tuple[int, str]]:
    """Return ``(line, message)`` for every hard-coded UI literal in ``source``."""
    masked = _mask(source)
    found: list[tuple[int, str]] = []
    for match in _TEXT_CALL.finditer(masked):
        args = _top_level_args(masked, match.end() - 1)
        if any(a.startswith('"') or _NAMED_TEXT_LITERAL.match(a) for a in args):
            found.append(
                (_line_of(masked, match.start()), "Text() with a string literal; use Strings (NFR-04)")
            )
    for match in _CONTENT_DESCRIPTION_LITERAL.finditer(masked):
        found.append(
            (
                _line_of(masked, match.start()),
                "contentDescription with a string literal; use Strings (NFR-04)",
            )
        )
    return sorted(found)


def strings_drift(source: str) -> list[str]:
    """Return problems if ``Strings.all`` does not list exactly the declared strings."""
    masked = _mask(source)
    declared = [m[1] for m in _STRING_DECL.finditer(masked) if m[1] != "all"]
    all_match = _ALL_DECL.search(masked)
    if all_match is None:
        return ["Strings.kt has no `val all = listOf(...)` (NFR-04)"]
    listed = [
        a for a in _top_level_args(masked, all_match.end() - 1) if re.fullmatch(r"\w+", a)
    ]
    problems = [f"Strings.{name} is missing from Strings.all (NFR-04)" for name in declared if name not in listed]
    problems += [f"Strings.all lists `{name}`, which is not a declared string (NFR-04)" for name in listed if name not in declared]
    if len(listed) != len(set(listed)):
        problems.append("Strings.all lists a string twice (NFR-04)")
    return problems


def main(argv: list[str]) -> int:
    src = pathlib.Path(argv[0] if argv else DEFAULT_SRC)
    strings = pathlib.Path(argv[1] if len(argv) > 1 else DEFAULT_STRINGS)
    status = 0
    if not src.is_dir():
        print(f"::error title=UI literal check::folder {src} does not exist (NFR-04)")
        return 1
    for path in sorted(src.rglob("*.kt")):
        for line, message in find_literals(path.read_text(encoding="utf-8")):
            print(f"::error file={path},line={line}::{message}")
            status = 1
    if not strings.is_file():
        print(f"::error title=Strings check::file {strings} does not exist (NFR-04)")
        return 1
    for problem in strings_drift(strings.read_text(encoding="utf-8")):
        print(f"::error file={strings}::{problem}")
        status = 1
    if status == 0:
        print(f"OK: no hard-coded UI text under {src}; Strings.all matches {strings.name}")
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
