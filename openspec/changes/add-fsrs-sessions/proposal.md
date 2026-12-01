# Change: add-fsrs-sessions

## Why

The backend stores lessons and cards (change #2), but nothing decides what Edgar learns today or when he sees a card again. The daily gate (#7) needs a well-defined "today's session", and the app's offline reviews (#5) need a scheduler they can reproduce on the phone. This change adds FSRS scheduling, the review endpoint that applies it, and the session endpoint that builds each day's work, plus a shared FSRS fixture that the Kotlin port will be tested against.

## What changes

- `learn_backend/scheduler.py` (stdlib): a port of py-fsrs 6.3.4's scheduler (FSRS-6 default parameters, retention 0.9, learning steps 1 min/10 min, relearning step 10 min, no fuzzing), mapped to our card states (`new` + `reps`/`lapses`). See `design.md` §1 for why it is a port and not py-fsrs at runtime.
- `backend/tests/fixtures/fsrs_cases.json`: reference cases generated from the port by `tests/fixtures/gen_fsrs_cases.py`, checked locally against the port and in CI against `fsrs==6.3.4` (new dev dependency) plus 200 random sequences.
- Alembic revision `0003` (after #4's `0002`): `cards.step` (with a state/step check) and `reviews.too_fast`. `CardOut` returns `step` (FR-04 modified).
- `POST /reviews`: client-generated UUID for idempotent replays, client `reviewed_at` for offline reviews, `duration_ms` < 3000 stored as `too_fast` but still scheduled; returns the review and the card's new FSRS state.
- `GET /session/today?tz=<IANA>`: the device's local day, due reviews (max `SESSION_MAX_REVIEWS`, default 20), then one new lesson and its unreviewed cards.
- `learn_backend/days.py` (stdlib day window), `learn_backend/clock.py` (overridable "now"), `SESSION_MAX_REVIEWS` in settings, compose and `.env.example`.
- CI "Image" step also checks the image resolves `Europe/Vilnius`. ADR-0001's Scheduling row is updated to "stdlib port on the backend, py-fsrs as the CI oracle".

## Dependencies

Backlog #2 `add-backend-core` (Done) and #4 `add-seed-content`, which lands first: it adds Alembic revision `0002` with `lessons.position` (API-created lessons get max + 1 in their topic) and `seed_key`. The new-lesson pick order uses `lessons.position`, and this change's revision is `0003` with `down_revision = "0002"`.

## Requirement IDs

- FR-01 Build today's session: due reviews (max 20, configurable), then 1 new lesson and its cards — `specs/sessions/spec.md` (ADDED; new capability `sessions`)
- FR-02 Schedule cards with FSRS (Again/Hard/Good/Easy) — `specs/scheduling/spec.md` (ADDED; new capability `scheduling`)
- FR-04 Cards with read-only FSRS state — `specs/content/spec.md` (MODIFIED: adds `step` to the FSRS state and a "Step matches the state" scenario)

No new IDs. The anti-gaming rule itself is FR-07 (#7); this change only stores `too_fast`.

## Test seams

- **Pure stdlib functions**, run locally with `cd backend && python3 -m pytest tests/unit`: `learn_backend.scheduler.review_card(card, rating, reviewed_at)`, `learn_backend.days.day_window(now, tz_name)`, `learn_backend.config.load_settings(env)`.
- **Shared fixture** `backend/tests/fixtures/fsrs_cases.json`: read by the unit test (against the port), by `tests/oracle/` in CI (against py-fsrs 6.3.4), and later by the Kotlin port's `commonTest` (#5).
- **HTTP API** through `TestClient` on the CI Postgres: `POST /reviews` and `GET /session/today` status codes and JSON; `GET /cards/{id}` for the stored card state. "Now" is set by overriding the `learn_backend.clock.get_now` dependency.
- **Database** through `db_session`: review rows (`too_fast`, count per `id`), the `cards.step` check constraint.

## Out of scope

- The daily gate, top-ups, what counts toward an unlock (FR-05–FR-08, #7). This change stores `too_fast` and nothing else for them.
- App side: Kotlin FSRS port, offline queue, sync (#5); session screen (#6). Batch review upload (`POST /reviews` takes one review; #5 may add a batch route).
- Optimising FSRS parameters from review history, per-user parameters, fuzzing, changing desired retention at runtime.
- Undoing a review, editing review history, rescheduling cards after a parameter change.
- A settings API for `SESSION_MAX_REVIEWS`. The `lessons.position` column itself (added by #4; this change only orders by it).
- Seed content (#4), news pipeline (#9). Laivavedys untouched.

## Changes during implementation

None yet.
