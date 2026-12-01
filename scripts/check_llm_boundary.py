#!/usr/bin/env python3
"""Keep provider details inside backend/src/learn_backend/llm/ (NFR-01, SEC-03).

    python3 scripts/check_llm_boundary.py [repo-root]

Scans git-tracked files under backend/src/ and prints `path:line: reason` for:
- a provider host, provider SDK import, `ollama`, the provider key variable or
  the `x-api-key` header in a file outside learn_backend/llm/;
- a hard-coded Claude model id anywhere (model names come only from env);
- an import of learn_backend.pipeline.fetch, learn_backend.pipeline.process,
  learn_backend.worker or learn_backend.grading.run from learn_backend/api/ or
  learn_backend/main.py (or schemas.py, grading/prompts.py, grading/queue.py, which
  the API loads): the API process never fetches URLs, runs the pipeline,
  loads the worker or loads model-calling grading code (NFR-01, FR-24).

Exit 1 on any hit, 2 if the root or the file list cannot be read, else 0.
"""

import ast
import re
import subprocess
import sys
from pathlib import Path

SRC = "backend/src/"
LLM_DIR = "backend/src/learn_backend/llm/"
API_DIR = "backend/src/learn_backend/api/"
MAIN = "backend/src/learn_backend/main.py"
# Modules outside api/ that the API process loads: held to the same import rule.
API_LOADED = (
    MAIN,
    "backend/src/learn_backend/schemas.py",
    "backend/src/learn_backend/grading/prompts.py",
    "backend/src/learn_backend/grading/queue.py",
)
# The API process never fetches URLs, runs the pipeline, loads the worker (SEC-03) or
# loads the grader's model-calling code (NFR-01); `grading.prompts` is allowed.
API_FORBIDDEN = (
    "learn_backend.pipeline.fetch",
    "learn_backend.pipeline.process",
    "learn_backend.worker",
    "learn_backend.grading.run",
)

OUTSIDE_LLM = (
    ("provider host outside llm/", re.compile(r"api\.anthropic\.com", re.IGNORECASE)),
    ("provider SDK import outside llm/", re.compile(r"^\s*(?:import|from)\s+anthropic\b")),
    ("local provider outside llm/", re.compile(r"ollama", re.IGNORECASE)),
    ("provider key variable outside llm/", re.compile(r"ANTHROPIC_API_KEY")),
    ("provider key header outside llm/", re.compile(r"x-api-key", re.IGNORECASE)),
)
MODEL_ID = ("hard-coded Claude model id", re.compile(r"claude-(?:haiku|sonnet|opus)[-\w.]*"))
MAX_BYTES = 5_000_000


def tracked_files(root: Path) -> list[str]:
    result = subprocess.run(
        ["git", "-C", str(root), "ls-files", "-z", "--", "backend/src"],
        capture_output=True,
        check=True,
    )
    return [name for name in result.stdout.decode("utf-8", "replace").split("\0") if name]


def _forbidden(name: str) -> str | None:
    """The forbidden module that `name` is or lies inside, else None."""
    for module in API_FORBIDDEN:
        if name == module or name.startswith(module + "."):
            return module
    return None


def _forbidden_imports(path: str, text: str) -> list[tuple[int, str]]:
    """(line, module) for imports of the worker side (fetcher, pipeline run, worker)."""
    try:
        tree = ast.parse(text, filename=path)
    except SyntaxError:
        # Unparseable: fall back to a plain text search.
        return [
            (number, module)
            for number, line in enumerate(text.splitlines(), start=1)
            for module in API_FORBIDDEN
            if module.removeprefix("learn_backend.") in line
        ]
    hits = []
    for node in ast.walk(tree):
        names: list[str] = []
        if isinstance(node, ast.Import):
            names = [alias.name for alias in node.names]
        elif isinstance(node, ast.ImportFrom):
            module = node.module or ""
            # Relative imports inside learn_backend: resolve against the package root.
            base = module if node.level == 0 else f"learn_backend.{module}".rstrip(".")
            if node.level > 0 and module.startswith("learn_backend"):
                base = module
            names = [base] + [f"{base}.{alias.name}" for alias in node.names]
            if any(alias.name == "*" for alias in node.names):
                # A star import loads whatever the package exposes: treat it as all of it.
                names += [m for m in API_FORBIDDEN if m.startswith(base + ".")]
        for name in names:
            module = _forbidden(name)
            if module is not None:
                hits.append((node.lineno, module))
                break
    return sorted(set(hits))


def scan_text(path: str, text: str) -> list[str]:
    patterns = [MODEL_ID]
    if not path.startswith(LLM_DIR):
        patterns = [*OUTSIDE_LLM, MODEL_ID]
    hits = []
    for number, line in enumerate(text.splitlines(), start=1):
        for what, pattern in patterns:
            if pattern.search(line):
                hits.append(f"{path}:{number}: {what}")
    if path.endswith(".py") and (path.startswith(API_DIR) or path in API_LOADED):
        for number, module in _forbidden_imports(path, text):
            short = module.removeprefix("learn_backend.")
            hits.append(f"{path}:{number}: the API imports {short} (SEC-03, NFR-01)")
    return hits


def scan(root: Path, files: list[str]) -> list[str]:
    hits = []
    for name in files:
        if not name.startswith(SRC):
            continue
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
    if not root.is_dir():
        print(f"root {root} does not exist")
        return 2
    try:
        files = tracked_files(root)
    except (OSError, subprocess.CalledProcessError) as exc:
        print(f"cannot list git-tracked files under {root}: {exc}")
        return 2
    hits = scan(root, files)
    for hit in hits:
        print(hit)
    if hits:
        print(f"{len(hits)} LLM boundary hit(s); see NFR-01 / SEC-03")
        return 1
    print(f"ok: {len(files)} tracked files under {SRC}, provider details only in llm/")
    return 0


if __name__ == "__main__":
    sys.exit(main())
