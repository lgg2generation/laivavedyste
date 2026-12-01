#!/usr/bin/env python3
"""FR-16 guard: the in-app YouTube player stays locked down. Stdlib only.

Fails when
(a) any file under ``learnApp/src`` contains ``addJavascriptInterface``,
    ``@JavascriptInterface`` or ``setWebContentsDebuggingEnabled``;
(b) ``android.webkit`` is imported in an ``androidMain`` file other than
    ``ui/media/YouTubeClipPlayer.android.kt``;
(c) that player file lacks one of the lock-down settings in ``REQUIRED``;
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

FORBIDDEN = ("addJavascriptInterface", "@JavascriptInterface", "setWebContentsDebuggingEnabled")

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
)

_WEBKIT_IMPORT = re.compile(r"^\s*import\s+android\.webkit\b", re.MULTILINE)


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
                        f"::error file={path},line={number}::{word}: the player gets no JavaScript bridge "
                        "and no web debugging (FR-16)"
                    )
        if "androidMain" in path.parts and path != player:
            for match in _WEBKIT_IMPORT.finditer(text):
                number = text.count("\n", 0, match.start()) + 1
                errors.append(
                    f"::error file={path},line={number}::android.webkit is imported outside {PLAYER.name}: "
                    "only the player file may use it (FR-16)"
                )
    if not player.is_file():
        errors.append(f"::error file={player}::player file missing: the lock-down cannot be checked (FR-16)")
        return errors
    text = _read(player) or ""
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
