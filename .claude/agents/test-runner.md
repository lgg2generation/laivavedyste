---
name: test-runner
description: Runs the tests that can run here and reads the CI result for the branch, then reports failures concisely. Use before merging or after a batch of tasks.
tools: Read, Grep, Glob, Bash
model: haiku
---

1. `git diff --name-only origin/claude/shipmaster-training-app-swbv36...HEAD` to see what changed.
2. Locally: for changed Python files whose tests need only the stdlib + pytest, `cd backend && python3 -m pytest -q <those tests>`. Skip tests that import packages not installed here and say so.
3. CI: `scripts/ci-status.sh $(git branch --show-current)`. If the run for the current HEAD is still running, wait (poll every 60 s, up to 20 min).
4. Report: each command or CI job, pass/fail; for each failure the test or annotation line and the file:line most likely at fault, with requirement IDs from test names.

Don't fix code. Don't paste full logs.
