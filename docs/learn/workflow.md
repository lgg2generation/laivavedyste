# How work flows — Learn to Unlock

Same spec-driven flow as Gidas (OpenSpec + Claude Code), adapted to: auto-approval, one fresh agent per change, CI as the build check, and no PR API.

## Per change (one fresh session each)

1. **Propose** — `/propose-change <id> <IDs>`: write `openspec/changes/<id>/` (`proposal.md`, `tasks.md`, spec deltas, `design.md` only for a real choice). Pick the next change from `docs/learn/backlog.md`.
2. **Review** — run `spec-reviewer`. Fix what it flags until it says **Ready**, then add `**Approved:** auto (spec-reviewer Ready), YYYY-MM-DD` to `proposal.md` and set the register rows to *Proposed*.
3. **Implement** — `/implement-change <id>`: branch `change/<id>`, tasks in order, test first where a scenario is named, one commit per task, tick `tasks.md`.
4. **Verify** — push; `scripts/ci-status.sh change/<id>` until the run finishes. Red → read the annotations, fix, push again.
5. **Review code** — `test-runner`, then `code-reviewer` (+ `security-reviewer` for `backend/` or blocker code) in parallel. Fix Blocking findings.
6. **Land and archive** — apply the spec deltas to `openspec/specs/`, move the folder to `openspec/changes/archive/YYYY-MM-DD-<id>/`, set register rows to *Spec*, mark the backlog row *Done*. Fast-forward the default branch to `change/<id>` and push.

## Orchestrated runs (cloud sessions)

Agents started by a session can't start reviewer agents themselves, so a run with Claude as orchestrator splits each change into fresh agents and runs the reviewers in between:

1. Proposer agent drafts the change folder (no Approved line).
2. Orchestrator runs `spec-reviewer`; the proposer fixes; repeat until **Ready**. Orchestrator adds the Approved line.
3. Fresh implementer agent builds every task up to "CI green".
4. Orchestrator runs `test-runner` + `code-reviewer` (+ `security-reviewer` for backend/blocker); the implementer fixes Should-fix and Blocking items.
5. Orchestrator archives and lands.

Independent changes (different apps, e.g. `learnApp` vs `backend`) run in parallel in separate git worktrees; shared files (`build.yml`, register, backlog) are reconciled at landing.

## Context hygiene

- The plan lives in `tasks.md`; a new session reads it and nothing else from history.
- Root `CLAUDE.md` = rules for everywhere; `learnApp/CLAUDE.md` and `backend/CLAUDE.md` = app conventions; `.claude/rules/` = file-type rules.
- Repeated mistake → one line in the nearest `CLAUDE.md` or rule. Decisions → ADR in `docs/learn/decisions/`.

## Small stuff

Typos, dependency bumps, refactors with no behaviour change: no proposal, just a commit on a branch with CI green.
