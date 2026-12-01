---
name: implement-change
description: Implement an approved Learn to Unlock OpenSpec change task by task, verify in CI, review, merge and archive. Invoke as /implement-change <change-id>.
argument-hint: "<change-id>"
disable-model-invocation: true
model: sonnet
effort: medium
---

Implement `openspec/changes/$ARGUMENTS/`.

1. Read `proposal.md`, `design.md` (if any), `tasks.md`, the spec deltas, root `CLAUDE.md` and the touched app's `CLAUDE.md`. **No `**Approved:**` line in `proposal.md` → stop.**
2. Branch `change/$ARGUMENTS` from the default branch (`claude/shipmaster-training-app-swbv36`).
3. For each unticked task, in order:
   - test first when the task names a scenario (`tdd` skill), then the code
   - Python stdlib-only logic: run it locally with `python3 -m pytest`. Everything else: push and check CI with `scripts/ci-status.sh change/$ARGUMENTS` (poll every ~60 s; Android builds take ~5–13 min). Push after every 1–3 tasks, not only at the end, so a red build points at a small diff.
   - tick the box and commit: `feat(<learnApp|backend>): <what> [IDs]`
   - reality contradicts the spec → update the spec delta in the same commit and note it in `proposal.md` under "Changes during implementation"
4. All tasks ticked and CI green: run `test-runner`; then in parallel `code-reviewer` and, for `backend/` or blocker code, `security-reviewer`. Fix every Blocking finding, push, wait for green.
5. Archive: apply the deltas to `openspec/specs/`, move the folder to `openspec/changes/archive/YYYY-MM-DD-$ARGUMENTS/`, register rows → *Spec*, backlog row → *Done*. Commit `docs(spec): archive $ARGUMENTS`.
6. Land: `git fetch --depth=50 origin claude/shipmaster-training-app-swbv36`, rebase onto it if needed, push the branch, wait for green, then `git push origin change/$ARGUMENTS:claude/shipmaster-training-app-swbv36`.
7. Reply with: what was built, CI run result, Should-fix findings left, anything Edgar must do by hand (keys, Tailscale, installing the APK).
