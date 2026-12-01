---
name: propose-change
description: Draft an OpenSpec change for Learn to Unlock from the backlog or requirement IDs, run spec-reviewer, and auto-approve when it says Ready. Invoke as /propose-change <change-id> <IDs or goal>.
argument-hint: "<change-id> <FR-/NFR-/SEC- IDs or goal>"
disable-model-invocation: true
model: opus
effort: high
---

Propose the change `$ARGUMENTS`.

1. Read `openspec/project.md`, `docs/learn/requirements/register.md`, `docs/learn/backlog.md`, `docs/learn/decisions/`, and the specs of the capabilities it touches. Check its backlog dependencies are *Done*; if not, stop and say which.
2. Create `openspec/changes/<change-id>/`:
   - `proposal.md` — Why · What changes · Requirement IDs · Test seams (the public interfaces tests observe: an HTTP endpoint, a pure Kotlin function, a repository) · Out of scope
   - `tasks.md` — numbered checkboxes, each one commit: one module or screen plus its tests, requirement ID in brackets. Last tasks: CI green, reviewers, archive.
   - `specs/<capability>/spec.md` — ADDED / MODIFIED / REMOVED requirements, every scenario WHEN/THEN and able to fail
   - `design.md` — only for a real technical choice
3. Run the `spec-reviewer` agent on the folder. Fix and re-run until **Ready**.
4. Add `**Approved:** auto (spec-reviewer Ready), YYYY-MM-DD` to `proposal.md`; set the register rows to *Proposed* and the backlog row to *In progress*. Commit `docs(spec): propose <change-id> [IDs]`.
5. Reply with the folder, a 5-line summary and the reviewer verdict. Do not write feature code.
