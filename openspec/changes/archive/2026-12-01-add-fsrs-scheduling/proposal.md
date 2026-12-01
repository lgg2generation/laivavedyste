# Change: add-fsrs-scheduling

## Why

The backend stores lessons and cards (change #2), but nothing decides when Edgar sees a card again. The app's offline reviews (#5) need a scheduler they can reproduce on the phone, and the daily session (#3b `add-daily-session`) and the gate (#7) need every answer stored with what it did to the schedule. This change adds FSRS scheduling, the review endpoint that applies it, and a shared FSRS fixture that the Kotlin port will be tested against. The daily session endpoint was split into #3b on the spec-reviewer's advice.

## What changes

- `learn_backend/scheduler.py` (stdlib): a port of py-fsrs 6.3.4's scheduler (FSRS-6 default parameters, retention 0.9, learning steps 1 min/10 min, relearning step 10 min, no fuzzing), mapped to our card states (`new` + `reps`/`lapses`). `design.md` §1 explains why it is a port and not py-fsrs at runtime; ADR-0001 has a dated amendment recording it.
- `backend/tests/fixtures/fsrs_cases.json`: reference cases generated from the port by `tests/fixtures/gen_fsrs_cases.py`, checked locally against the port and in CI against `fsrs==6.3.4` (new dev dependency, exact pin; exception noted in `backend/CLAUDE.md`) plus 200 random sequences.
- Alembic revision `0003` (after #4's `0002`): `cards.step` (with a state/step check), `reviews.too_fast`, `reviews.applied`. `CardOut` returns `step` (FR-04 modified).
- `POST /reviews`: client-generated UUID for idempotent replays (`id_conflict` 409 for a reused id), client `reviewed_at` for offline reviews, a review older than the card's last review stored as history (`applied` false, card unchanged), `duration_ms` < 3000 stored as `too_fast` but still scheduled; returns the review and the card's FSRS state.
- `learn_backend/clock.py`: an overridable "now" dependency, reused by #3b.

## Dependencies

Backlog #2 `add-backend-core` (Done) and #4 `add-seed-content` (Done), which landed first: it adds Alembic revision `0002` (`lessons.position`, `seed_key`). This change's revision is `0003` with `down_revision = "0002"`. Backlog #3b `add-daily-session` builds on this change.

## Requirement IDs

- FR-02 Schedule cards with FSRS (Again/Hard/Good/Easy) — `specs/scheduling/spec.md` (ADDED; new capability `scheduling`)
- FR-04 Cards with read-only FSRS state — `specs/content/spec.md` (MODIFIED: adds `step` to the FSRS state and a "Step matches the state" scenario)

No new IDs. The anti-gaming rule itself is FR-07 (#7); this change only stores `too_fast`.

## Test seams

- **Pure stdlib function**, run locally with `cd backend && python3 -m pytest tests/unit`: `learn_backend.scheduler.review_card(card, rating, reviewed_at)`.
- **Shared fixture** `backend/tests/fixtures/fsrs_cases.json`: read by the unit test (against the port), by `tests/oracle/` in CI (against py-fsrs 6.3.4), and later by the Kotlin port's `commonTest` (#5).
- **HTTP API** through `TestClient` on the CI Postgres: `POST /reviews` status codes and JSON; `GET /cards/{id}` for the stored card state. "Now" is set by overriding the `learn_backend.clock.get_now` dependency.
- **Database** through `db_session`: review rows (`too_fast`, `applied`, count per `id`), the `cards.step` check constraint.

## Out of scope

- `GET /session/today`, the day window and the review limit (FR-01, #3b `add-daily-session`).
- The daily gate, top-ups, what counts toward an unlock (FR-05–FR-08, #7). This change stores `too_fast` and `applied` and nothing else for them.
- App side: Kotlin FSRS port, offline queue, sync (#5); session screen (#6). Batch review upload (`POST /reviews` takes one review; #5 may add a batch route).
- Re-running FSRS over a reordered history; undoing or editing reviews; rescheduling after a parameter change.
- Optimising FSRS parameters from review history, per-user parameters, fuzzing, changing desired retention at runtime.
- Seed content (#4), news pipeline (#9). Laivavedys untouched.

## Changes during implementation

- Task 1: `design.md` §1 port rules completed from the py-fsrs source (docs build of `fsrs/scheduler.py`): the forget stability is `min(long-term, S / e^(w17·w18))`, the recall/forget formulas and the 0.001 floor are spelled out, and the step guard and UTC handling are noted. The short-term growth clamp (≥ 1 for Hard, Good and Easy only, not Again) was confirmed as written.
- Task 4 (orchestrator's decision): this change was built in parallel with #4 `add-seed-content` instead of after it, with `down_revision = "0001"` so CI worked on the branch alone. After #4 landed (`0002_seed_keys.py`), the branch was rebased onto it and revision `0003` (file `0003_fsrs_scheduling.py`) re-pointed to `down_revision = "0002"` (`Revises: 0002`). Lesson ordering and `lessons.position` are untouched here.
- Review fixes (code + security review, no Blocking):
  - `reviewed_at` before 2020-01-01T00:00:00Z (fixed epoch) is a 422; NUL in `answer_text` (and in every card text field, which share `CardText`) is a 422. Added to the "Invalid review" scenario.
  - `design.md` §1: step rules written as an ordered list keyed on the step count; Review + Again without relearning steps stays `review`; every `ValueError` case listed.
  - Migration 0003 backfills `step = 0` for learning/relearning cards before the check; the docstring says what `downgrade()` loses.
  - Fixture: `step-guard` (learning card past the configured steps) and `half-even` (S = 4.5 → 4 days) kinds, both required by the coverage test; "Fixture covers every path" names them.
  - The 409 response is built per call; the unreachable foreign-key branch in `POST /reviews` is removed with a comment why.

**Approved:** auto (spec-reviewer Ready), 2026-12-01
