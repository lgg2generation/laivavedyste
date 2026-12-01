# Change: add-daily-session

## Why

The daily gate (#7) unlocks social media once "today's session" is done, so the session must be well defined: which reviews, how many, which new lesson, and what "today" means on Edgar's phone. With FSRS scheduling and `POST /reviews` in place (#3 `add-fsrs-scheduling`), this change builds the session each day: due reviews up to a per-day limit, then one new lesson. It was split from #3 on the spec-reviewer's advice.

## What changes

- `GET /session/today?tz=<IANA>`: the device's local day (`date`, `day_start`, `day_end`, DST-correct), due reviews from active lessons: cards already reviewed today that are due again are always returned, other due cards up to `SESSION_MAX_REVIEWS` − cards already reviewed today (default 20 per local day), `reviews_due_total`, `reviews_done_today`, and one new lesson with its unreviewed and due-today cards.
- New-lesson rule: the first active lesson (topic position, lesson position, created_at, id) that had an unreviewed card at the start of the day, so only one new lesson appears per day.
- `learn_backend/days.py` (stdlib day window), `learn_backend/sessions.py` (queries), `api/sessions.py`.
- `SESSION_MAX_REVIEWS` in settings (1–200, default 20), compose and `.env.example`.
- CI "Image" step also checks the image resolves `Europe/Vilnius`.

## Dependencies

Backlog #3 `add-fsrs-scheduling` (`POST /reviews`, `cards.step`, `reviews.applied`, `clock.get_now`) and through it #4 `add-seed-content` (`lessons.position`). No migration in this change.

## Requirement IDs

- FR-01 Build today's session: due reviews (max 20, configurable), then 1 new lesson and its cards — `specs/sessions/spec.md` (ADDED; new capability `sessions`)

No new IDs.

## Test seams

- **Pure stdlib functions**, run locally with `cd backend && python3 -m pytest tests/unit`: `learn_backend.days.day_window(now, tz_name)` (skips without tzdata), `learn_backend.config.load_settings(env)`.
- **HTTP API** through `TestClient` on the CI Postgres: `GET /session/today` JSON. "Now" is set by overriding `learn_backend.clock.get_now`; review history is created through `POST /reviews`; `lessons.position` is set through `db_session`.

## Out of scope

- What "session done" means and the gate itself (FR-05–FR-08, #7); the session screen (#6).
- Computing the session offline on the phone (#5 ports the same rule).
- A settings API for `SESSION_MAX_REVIEWS`; per-topic limits; more than one new lesson per day.
- Laivavedys untouched.

## Changes during implementation

- Scenario "Lesson stays new until every card has a review": the reviewed card is rated Easy yesterday through `POST /reviews`, which makes it due in 7 days, not 5 (a new card rated Easy is due 8 days later under FR-02; the scenario's point, not due today, is unchanged).
- `api/errors.field_errors` gained a `location` argument so the 422 for a bad `tz` has FastAPI's `["query", "tz"]` shape.
- Review fixes (code-review, no Blocking; orchestrator decision):
  - FR-01 now says `reviews_done_today` counts today's reviews "whatever the status of the card's lesson"; scenario "Only active lessons count" gained an archived card answered today (`reviews_done_today` 1). design.md §3 notes for #5 that the phone needs those review rows to count offline.
  - New tests: `reviews` merges Again and fresh cards by `due` then `id` below the cap (incl. a `due` tie); card-`id` tie-break on equal `due`; new-lesson `created_at`/`id` tie-breakers; `new_lesson.cards` `created_at`/`id` order.
  - design.md §3: ids order as unsigned bytes / lowercase hex (the phone must not use Kotlin's signed `UUID.compareTo`); `again` and `new_lesson.cards` capped at 500 rows as a guard (`sessions.MAX_UNCAPPED_ROWS`); READ COMMITTED may let the counts disagree by a concurrent review, noted for #7.
  - `field_errors(location: Literal["body", "query"])`; `_outside` renamed `_not_in_lesson`; unused test fixture params dropped.
- `day_window` rejects malformed names with a character whitelist (letters, digits, `_`, `+`, `-`, `/`-separated segments, no `.`/`..`) before any zone lookup; a naive `now` is a `TypeError` (programming error, never a 422).

**Approved:** auto (spec-reviewer Ready), 2026-12-01
