# Change: add-explain-grading

## Why

FR-15 (explain-it-back cards) needs two halves: the phone turns speech into text, and a model grades that text against the lesson. Edgar chose Claude now (Sonnet for grading, ADR-0001), all model calls through `backend/llm` (NFR-01), no keys in the app (NFR-02), and answers treated as data (SEC-01). This change builds the backend half, so the app half (`add-explain-it-back`) only needs an HTTP client. It is split out because #8 `add-rich-media` is being built in the app right now: the backend half can be built in parallel (its only app file is `SessionBuilder.kt`, for FR-01 parity), and the app half waits for #8 to land.

Today the API rejects `explain_back` cards (FR-04), the seed format has no way to write them (FR-17), only the worker holds the provider key and only for the pipeline's `score` and `draft` roles (NFR-01), and `reviews.llm_grade` is an unused column.

## What changes

- **Cards:** the API accepts `explain_back` cards (prompt + answer = the key points; no options) through the shared `content_rules.card_errors`, so `POST`/`PATCH /cards` and the seed validator take them (FR-04). The pipeline's draft schema still offers only `recall` and `multiple_choice` (unchanged).
- **Seed:** `### explain <key>` blocks (`Q:`, `A:` ≤ 400 characters, optional `Why:`; at most one per lesson, not counted in the 3–8 cards), and one explain card added to each of the 14 Phase 1 lessons (FR-17).
- **Learned lessons stay learned (FR-01):** a lesson is new only while none of its cards has a review; new cards of a learned lesson (the 14 explain cards after a re-import) are introduced in the review part, count toward the daily review cap, and the lesson text is not shown again. Backend `sessions.py` and the phone's `SessionBuilder.kt` change together (`design.md` §11).
- **Grades (FR-24, new):** `grades` table keyed by the answer's client-generated review id; `POST /grades` (202, idempotent, 20 live grades at most), `GET /grades/{review_id}`; a new `grader` compose service (`python -m learn_backend.worker grade-loop`, same image, no port) that grades pending grades one at a time with role `grade`, five data blocks, a strict JSON schema (`score` 0–3, `missing_points`, `feedback`), its own rolling 24 h token cap and `llm_calls` logging; `suggested_rating = score + 1`. Live grades (Edgar waiting) are graded before late ones. The API process still holds no key (`design.md` §1).
- **Late grading:** `POST /reviews` of an `explain_back` card with an answer and no grade (an answer recorded offline) queues a grade for it. A grade never changes a review's rating or the card's schedule.
- **LLM module (NFR-01, SEC-01):** model role `grade` and `LLM_MODEL_GRADE`; each process requires only its own roles' model variables; the data-block preamble no longer says "copied from the web" (it now also carries lesson text and learner answers); `reviews.llm_grade` is dropped in favour of `grades`.
- **Compose and checks:** `grader` service with `ANTHROPIC_API_KEY`, `LLM_MODEL_GRADE`, `GRADE_MAX_TOKENS_PER_DAY`, `GRADE_POLL_SECONDS`; `check_compose_binding.py` allows the key in `worker` and `grader` only and checks `grader`'s image, command and ports; `.env.example`; the CI Compose binding step; two ADR-0001 amendments (grading process; speech on-device only).

## Dependencies

Backlog #9 `add-news-pipeline` (Done: `llm/`, `llm_calls`, budgets, worker) and #4 `add-seed-content` (Done). No app dependency. #8 `add-rich-media` runs in parallel in `learnApp/`; this change touches one app file, the pure `domain/session/SessionBuilder.kt` (FR-01 parity), which #8 does not edit, and possibly shares the Alembic chain (`design.md` §9).

## Requirement IDs

- FR-24 Grade an explanation against its lesson — `specs/content/spec.md` (ADDED; new ID, added to the register as *Planned*)
- FR-01 Today's session — `specs/sessions/spec.md` (MODIFIED: a lesson with a reviewed card is learned; its new cards join the reviews)
- FR-04 Recall and multiple-choice cards with FSRS state — `specs/content/spec.md` (MODIFIED: `explain_back` accepted)
- FR-17 Seed content — `specs/content/spec.md` (MODIFIED: explain blocks, one per Phase 1 lesson)
- NFR-01 All LLM calls through `backend/llm` — `specs/backend/spec.md` (MODIFIED: role `grade`, grader holds the key)
- SEC-01 Fetched content and user answers are data — `specs/pipeline/spec.md` (MODIFIED: grading blocks, neutral preamble, a grade cannot set a rating)

FR-02 (`POST /reviews`) is used as written: late grading is an addition FR-24 states, and the review's stored fields and schedule do not change. NFR-02, NFR-03 and SEC-02 hold unchanged (the new routes are behind the token; the key stays in env, now in two services that publish no port).

## Test seams

- **HTTP** (`tests/api/`, `TestClient`): `GET /session/today` (FR-01), `POST /grades`, `GET /grades/{review_id}`, `POST /reviews` (late grading), `POST`/`PATCH`/`DELETE /cards`.
- **Grader** (`tests/db/`): `grading.grade_once(session, provider, settings, now) -> Literal["graded", "idle"]` with `FakeProvider` (scripted replies, recorded calls and blocks); `llm_calls` rows; `caplog`.
- **Pure** (`tests/unit/`, stdlib): `grading.suggested_rating`, `grading.prompts` (schema passes `check_schema`; block builder), `grade_loop(grade_once, sleep, poll_s, iterations)`, `load_grader_settings`, `load_llm_settings`, `ClaudeProvider` over `httpx.MockTransport`, `render_data_blocks` preamble, seed `load_seed` on fixtures, `content_rules.card_errors`.
- **Pure Kotlin** (`learnApp` `commonTest`): `SessionBuilder.build` on the FR-01 scenarios' data ("App picks the same new lesson").
- **Scripts:** `scripts/check_compose_binding.py` on the real compose config and JSON fixtures (`Backend tests` job).
- **Not tested automatically / by hand (Edgar):** set `LLM_MODEL_GRADE` in `backend/.env` before pulling this change; after deploy, `docker compose up -d grader` and check one real grade (`POST /grades` for an explain card, then `GET /grades/<id>`). Re-import `seed/phase1` only after `add-explain-it-back` has landed and its APK is installed (the current app would show explain cards as recall cards and every answer would queue a late grade).

## Out of scope

- The app: speech-to-text, the explain card screen, the grade client (`add-explain-it-back`).
- Showing late grades anywhere; changing a schedule from a grade; regrading on demand.
- Pipeline drafts with explain cards (the draft schema keeps `recall` / `multiple_choice`); a repair call for an invalid grade.
- A local model provider (later, behind the same interface).
- `code` and `image_occlusion` cards.

## Changes during implementation

- **Renumbered FR-23 → FR-24** (coordinator, 2026-12-01): #8 `add-rich-media` owns FR-23. Commits before `docs(openspec): renumber explain grading to FR-24` still say FR-23.
- **Grade result check:** `ck_grades_done_has_result` is `CASE WHEN status = 'done' THEN score, missing_points and feedback all set ELSE all null END`. The design's `(status = 'done') = (all set)` let a `pending` grade carry a score, which "The grades schema" forbids.
- **Extra index** `ix_grades_card_id`, so `ON DELETE CASCADE` from `cards` does not scan `grades`.
- **Downgrade** deletes `llm_calls` rows with purpose `grade` before restoring the old purpose check (which would reject them).
- **Invalid grade output** is recorded in `llm_calls.error` as `invalid output (<n> errors)` only, not the schema error paths: an extra property name chosen by the model could otherwise echo answer text.
- A **non-retryable provider error** also counts the attempt (`attempts + 1`) when it fails the grade.
- `GraderSettings` and `load_grader_settings` live in `worker/settings.py` beside the worker's settings; `grade_once` takes them for `max_tokens_per_day`.
- `grade_loop` sleeps after `idle` or an error also on its last bounded iteration, which is what "The grader loop" counts (3 sleeps in 4 runs).
- `tests/api/test_nfr01_api_settings.py` also checks that a fresh API process does not load `learn_backend.grading.run`.
- **Review fixes (2026-12-01):**
  - An unexpected exception inside `complete_json` now records an `llm_calls` row (outcome `error`, the exception type, one unconfirmed-attempt estimate) in the grader and, the same gap, in the pipeline's `_call` (NFR-01).
  - A grade reply whose `feedback` or `missing_points` holds a C0 control other than tab or newline, DEL, or a bidi control (U+202A–U+202E, U+2066–U+2069) fails the grade with `invalid_output`, without a retry (SEC-01).
  - Result writes are conditional on the grade still being `grading` with the claim's `claimed_at`; a result for a claim lost to the stale reset is dropped with a log line. A `done` grade clears `claimed_at`, and `graded_at` is the claim time plus the time the grading took.
  - `grade_loop` backs off on consecutive unexpected errors, doubling from `GRADE_POLL_SECONDS` up to 60 s, and resets after a run that grades or finds nothing.
  - `POST /grades` counts the live queue under `pg_advisory_xact_lock`. The queue code (`live_queue_full`, `add_late_grade`) moved to `grading/queue.py`, which both routers import. The late-grade blank check applies to the cut text.
  - `check_llm_boundary.py` holds `schemas.py`, `grading/prompts.py` and `grading/queue.py` to the API's import rule. `check_compose_binding.py` rejects an `entrypoint` on `worker` or `grader`.
  - The claim index keeps `source`: the API's live-queue count filters on status and source.

**Approved:** auto (spec-reviewer Ready), 2026-12-01
