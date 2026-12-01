#!/usr/bin/env python3
"""FR-16 guard: the in-app YouTube player stays locked down. Stdlib only.

Fails when
(a) any file under ``learnApp/src`` contains a word of ``FORBIDDEN`` (a
    JavaScript bridge, web messaging, ``androidx.webkit``, web debugging) or a
    loosening setting of ``LOOSENING`` (file/content access on, file-URL
    access, mixed content allowed, third-party cookies on);
(b) ``android.webkit.`` appears anywhere under ``learnApp/src`` outside
    ``ui/media/YouTubeClipPlayer.android.kt``;
(c) that player file lacks, in code (comments and string literals do not
    count), one of the lock-down settings in ``REQUIRED``;
(d) the player file is missing.

Text checks are crude on purpose: each fails visibly when a setting is dropped.
What text cannot prove (e.g. that ``onRenderProcessGone`` returns true) is the
security reviewer's job (``add-rich-media`` design §7).

Usage: check_player_lockdown.py [repo_root]   (default .)
Prints ``::error`` annotations and exits 1 on any finding.
"""

from __future__ import annotations

import pathlib
import re
import sys

PLAYER = pathlib.PurePosixPath(
    "learnApp/src/androidMain/kotlin/lt/ekdev/learnunlock/ui/media/YouTubeClipPlayer.android.kt"
)

FORBIDDEN = (
    "addJavascriptInterface",
    "@JavascriptInterface",
    "setWebContentsDebuggingEnabled",
    "androidx.webkit",
    "addWebMessageListener",
    "createWebMessageChannel",
    "postWebMessage",
    "allowFileAccessFromFileURLs",
    "allowUniversalAccessFromFileURLs",
    "MIXED_CONTENT_ALWAYS_ALLOW",
)

LOOSENING: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("allowFileAccess = true", re.compile(r"allowFileAccess\s*=\s*true")),
    ("allowContentAccess = true", re.compile(r"allowContentAccess\s*=\s*true")),
    ("setAcceptThirdPartyCookies(..., true)", re.compile(r"setAcceptThirdPartyCookies\s*\([^)]*,\s*true\s*\)")),
)

REQUIRED = (
    "allowFileAccess = false",
    "allowContentAccess = false",
    "setGeolocationEnabled(false)",
    "MIXED_CONTENT_NEVER_ALLOW",
    "setSupportMultipleWindows(false)",
    "mediaPlaybackRequiresUserGesture = true",
    "loadDataWithBaseURL(",
    "setAcceptThirdPartyCookies(",
    "onRenderProcessGone",
    "javaScriptCanOpenWindowsAutomatically = false",
    "onPermissionRequest",
    "onPageStarted",
)

_WEBKIT = re.compile(r"android\.webkit\.")


def mask(source: str) -> str:
    """Blank out comments and string/char literal contents, keeping newlines."""
    out: list[str] = []
    i, n = 0, len(source)
    while i < n:
        if source.startswith("//", i):
            j = source.find("\n", i)
            j = n if j < 0 else j
            out.append(" " * (j - i))
            i = j
        elif source.startswith("/*", i):
            j = source.find("*/", i + 2)
            j = n if j < 0 else j + 2
            out.append("".join(c if c == "\n" else " " for c in source[i:j]))
            i = j
        elif source.startswith('"""', i):
            j = source.find('"""', i + 3)
            j = n if j < 0 else j + 3
            out.append("".join(c if c == "\n" else " " for c in source[i:j]))
            i = j
        elif source[i] in "\"'":
            quote, j = source[i], i + 1
            while j < n and source[j] != quote and source[j] != "\n":
                j += 2 if source[j] == "\\" else 1
            j = min(j + 1, n)
            out.append(" " * (j - i))
            i = j
        else:
            out.append(source[i])
            i += 1
    return "".join(out)


def _read(path: pathlib.Path) -> str | None:
    try:
        return path.read_text(encoding="utf-8")
    except UnicodeDecodeError:
        return None  # binary resources cannot hold code


def check(root: pathlib.Path) -> list[str]:
    """Return ``::error`` lines for every finding under ``root``."""
    errors: list[str] = []
    src = root / "learnApp" / "src"
    player = root / PLAYER
    if not src.is_dir():
        return [f"::error title=Player lock-down::folder {src} does not exist (FR-16)"]
    for path in sorted(p for p in src.rglob("*") if p.is_file()):
        text = _read(path)
        if text is None:
            continue
        for number, line in enumerate(text.splitlines(), start=1):
            for word in FORBIDDEN:
                if word in line:
                    errors.append(
                        f"::error file={path},line={number}::{word}: the player gets no JavaScript bridge, "
                        "no web messaging, no web debugging and no loosened access (FR-16)"
                    )
            for word, pattern in LOOSENING:
                if pattern.search(line):
                    errors.append(f"::error file={path},line={number}::{word}: the player stays locked down (FR-16)")
            if path != player and _WEBKIT.search(line):
                errors.append(
                    f"::error file={path},line={number}::android.webkit used outside {PLAYER.name}: "
                    "only the player file may use it (FR-16)"
                )
    if not player.is_file():
        errors.append(f"::error file={player}::player file missing: the lock-down cannot be checked (FR-16)")
        return errors
    text = mask(_read(player) or "")
    for setting in REQUIRED:
        if setting not in text:
            errors.append(f"::error file={player}::lock-down setting missing: {setting} (FR-16)")
    return errors


def main(argv: list[str]) -> int:
    root = pathlib.Path(argv[0] if argv else ".")
    errors = check(root)
    for line in errors:
        print(line)
    if errors:
        return 1
    print(f"OK: player locked down ({PLAYER.name})")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
