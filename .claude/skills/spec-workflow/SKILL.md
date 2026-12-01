---
name: spec-workflow
description: Propose, implement or archive a Learn to Unlock OpenSpec change. Use when starting a feature, when asked to "propose", "spec", "plan" or "archive" a change, or when work references FR-/NFR-/SEC- IDs.
---

The flow is in `docs/learn/workflow.md`; the commands are `/propose-change` and `/implement-change`.

**Spec format** (`openspec/project.md`):

```markdown
## ADDED Requirements

### Requirement: FR-02 Schedule cards with FSRS
The backend SHALL compute each card's next due date with FSRS from its stability, difficulty and the rating given.

#### Scenario: Again shortens the interval
- **WHEN** a card due today with stability 10 is rated Again
- **THEN** its new due date is within 1 day of the review time
```

Rules that keep it honest:
- Every THEN can fail visibly: a status code, a row, a date, a screen element, an app that stays blocked.
- One requirement per ID; new IDs go in the register first.
- `tasks.md` items are commit-sized and each maps to a requirement or to CI/review/archive.
- Archive = deltas applied to `openspec/specs/<capability>/spec.md` (create the file if new, with a `# <Capability>` title and `## Requirements`), folder moved to `archive/YYYY-MM-DD-<id>/`.
