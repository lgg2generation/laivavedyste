#!/usr/bin/env python3
"""Fail if LLM provider keys or provider calls are committed (NFR-02, SEC-02).

    python3 scripts/check_no_provider_keys.py [repo-root]

Scans git-tracked files only:
- key shapes (`sk-ant-…`, `sk-proj-…`, generic `sk-` + 40 chars) anywhere,
  except under scripts/tests/fixtures/;
- provider API hosts and key variable names under learnApp/, because the app
  must reach models only through the backend.

Prints `path:line: what` for each hit, never the matched text. Exit 1 on any
hit, 2 if the file list cannot be read, else 0.
"""

import re
import subprocess
import sys
from pathlib import Path

KEY_PATTERNS = (
    ("Anthropic API key", re.compile(r"\bsk-ant-[A-Za-z0-9_-]{20,}")),
    ("OpenAI project key", re.compile(r"\bsk-proj-[A-Za-z0-9_-]{20,}")),
    ("provider API key", re.compile(r"\bsk-[A-Za-z0-9_-]{40,}")),
)
APP_PATTERNS = (
    ("provider API host in the app", re.compile(r"api\.anthropic\.com|api\.openai\.com")),
    (
        "provider key name in the app",
        re.compile(r"\b\w*(?:ANTHROPIC|OPENAI|CLAUDE)\w*_?(?:API_)?KEY\b|(?i:x-api-key)"),
    ),
)
KEY_EXEMPT_PREFIX = "scripts/tests/fixtures/"
APP_PREFIX = "learnApp/"
MAX_BYTES = 5_000_000


def tracked_files(root: Path) -> list[str]:
    result = subprocess.run(
        ["git", "-C", str(root), "ls-files", "-z"],
        capture_output=True,
        check=True,
    )
    return [name for name in result.stdout.decode("utf-8", "replace").split("\0") if name]


def scan_text(path: str, text: str) -> list[str]:
    patterns = []
    if not path.startswith(KEY_EXEMPT_PREFIX):
        patterns.extend(KEY_PATTERNS)
    if path.startswith(APP_PREFIX):
        patterns.extend(APP_PATTERNS)
    hits = []
    for number, line in enumerate(text.splitlines(), start=1):
        for what, pattern in patterns:
            if pattern.search(line):
                hits.append(f"{path}:{number}: {what}")
                break
    return hits


def scan(root: Path, files: list[str]) -> list[str]:
    hits = []
    for name in files:
        path = root / name
        try:
            if not path.is_file() or path.is_symlink() or path.stat().st_size > MAX_BYTES:
                continue
            data = path.read_bytes()
        except OSError:
            continue
        if b"\0" in data:
            continue
        hits.extend(scan_text(name, data.decode("utf-8", "replace")))
    return hits


def main(argv: list[str] | None = None) -> int:
    args = sys.argv[1:] if argv is None else argv
    root = Path(args[0] if args else ".").resolve()
    try:
        files = tracked_files(root)
    except (OSError, subprocess.CalledProcessError) as exc:
        print(f"cannot list git-tracked files under {root}: {exc}")
        return 2
    hits = scan(root, files)
    for hit in hits:
        print(hit)
    if hits:
        print(f"{len(hits)} provider key or provider call hit(s); see NFR-02 / SEC-02")
        return 1
    print(f"ok: {len(files)} tracked files, no provider keys or app provider calls")
    return 0


if __name__ == "__main__":
    sys.exit(main())
