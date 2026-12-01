# Project: Learn to Unlock

An Android app (iOS later) that locks social media until the day's learning session is done. Content lives in a FastAPI + Postgres backend on Edgar's mini PC; a news pipeline adds new AI-engineering material through an approval inbox. Product design: https://claude.ai/artifact/KgXXDgNHw193CmxWTnhdDU

Laivavedys (`composeApp/`) shares this repo but has no specs here.

## Conventions

- Requirement titles start with their ID from `docs/learn/requirements/register.md`: `### Requirement: FR-02 Schedule cards with FSRS`.
- Requirement text uses SHALL / MUST. Every requirement has at least one `#### Scenario:` with **WHEN** and **THEN**; the THEN must be observable and able to fail (a status code, a row, a scheduled date, a screen state, a blocked app).
- Capabilities (one folder each under `specs/`): `content`, `scheduling`, `sessions`, `sync`, `app`, `blocker`, `pipeline`, `backend`.
- Changes: `openspec/changes/<verb-noun>/` with `proposal.md`, `tasks.md`, optional `design.md`, and `specs/<capability>/spec.md` deltas (`## ADDED Requirements`, `## MODIFIED Requirements` with full text, `## REMOVED Requirements` with Reason and Migration).
- `proposal.md` sections: Why · What changes · Requirement IDs · Test seams · Out of scope · Approved line.
