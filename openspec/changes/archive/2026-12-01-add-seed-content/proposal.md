# Change: add-seed-content

## Why

The backend (change #2) can store lessons and cards, but there is nothing in it. Without content, the session builder (#3), sync (#5) and the session screen (#6) have nothing real to work on, and the daily gate would lock social media behind an empty session. Edgar's learning goal is Phase 1 of his AI Engineer Learning Plan, "LLM fundamentals and API engineering" (he is a senior frontend/FastAPI developer moving into AI engineering, 8–10 h/week). He decided the seed goes straight in as `active`, without passing through the inbox (backlog decisions, 2026-12-01).

Content will be rewritten as Edgar studies it, so the seed must live in the repo as readable files, be checked before it reaches the database, and be re-importable without creating duplicates or wiping his review history.

## What changes

- **Seed files** under `backend/seed/phase1/`: a `seed.json` manifest (set name, topics) and one Markdown file per lesson (`NN-<lesson-key>.md`): a small front-matter header, the lesson body, then its cards in a line-based block. Format in `design.md`.
- **Phase 1 content**: 12–15 text lessons (2–5 minute reads) and 70–90 cards (mostly typed-answer `recall`, 10–35 % `multiple_choice`), written to the quality rules in `design.md`. The last lesson is the phase project brief: a structured extractor with a multi-model comparison.
- **Validator** `python3 -m learn_backend.seeding check <dir>` (stdlib only, runs in the sandbox and in CI): parses the files and applies the API's own rules (`content_rules.lesson_errors` / `card_errors`, plus the API's length limits, which move from `schemas.py` into `content_rules.py` so the two cannot drift) and the seed's stricter rules. Errors print as `path:line: message`; `--format github` prints `::error file=…,line=…::` annotations.
- **Import command** `python -m learn_backend.seeding import <dir> [--dry-run]`: validates first, then upserts topics → lessons (new ones `active`) → cards through the backend's SQLAlchemy layer in one transaction. Idempotent through stable keys: re-running updates changed rows and creates nothing twice. Card FSRS state, review history and a lesson's status that Edgar changed are never touched. `--dry-run` prints the plan and rolls back.
- **Schema** (Alembic revision `0002`): `lessons.position` (seed order), `lessons.seed_key` and `cards.seed_key` (nullable, unique). `LessonOut` gains `position`, which is read-only through the API; `GET /lessons` orders by `position`, then `created_at`, `id`. A lesson created through the API gets `position` = highest in its topic + 1 (0 if the topic is empty), so inbox and shared lessons sort after the seeded ones (FR-03 MODIFIED).
- **Content checks**: every seed lesson needs an `https://` `source` (primary docs) and a `## Key points` section; a unit test fails on undated prices, `per 1M tokens` and model-version names; a fresh reviewer records a per-lesson verdict in `content-review.md` before CI-green.
- **Image and CI**: the Docker image includes `seed/` so the import runs with `docker compose exec api python -m learn_backend.seeding import seed/phase1`; the `Backend tests` job gains a "Seed content" step running the validator with `--format github`.

## Requirement IDs

- FR-17 Seed content: Phase 1 of the AI Engineer Learning Plan, active without review — `specs/content/spec.md` (ADDED)
- FR-03 Lessons of four types grouped by topic — `specs/content/spec.md` (MODIFIED: lesson list order by `position`, `position` read-only, API-created lessons go last in their topic)

No new IDs.

**Ordering:** depends on change #2 (Done). Change #3 `add-fsrs-sessions` uses `lessons.position` to pick the next new lesson, so #3 lands after this change (#4).

## Test seams

- **Pure stdlib functions** (`tests/unit/`, run locally with `cd backend && python3 -m pytest tests/unit`): `learn_backend.seeding.format.load_seed(path) -> (SeedSet | None, list[SeedError])` where `SeedError` carries `path`, `line`, `message`; the CLI `main(argv) -> int` for `check` (exit code and stdout). Fixture seed folders under `backend/tests/unit/fixtures/seed/` (one valid, one per error class). The real `backend/seed/phase1/` is also loaded by a unit test that asserts it is valid and within the volume bounds.
- **Import through a database session** (`tests/db/`, CI): `learn_backend.seeding.importer.import_seed(session, seed_set, dry_run=False) -> ImportReport` on the `db_session` fixture's rolled-back connection. Observed through rows (`select` on topics/lessons/cards/reviews) and the report's counts. It never commits; the CLI commits.
- **CLI exit codes** for `import`: `main(argv, env=None, connect=None) -> int`, where `connect(database_url)` returns a session factory. CI tests (`tests/db/`) pass a `connect` bound to the test's connection, so a validation failure (exit 1) leaves no rows; the local unit test passes `env={}` and a spy `connect` that must never be called.
- **HTTP API** (`tests/api/`, CI): `GET /lessons?topic_id=…` returns imported lessons active and in seed order, with `position`; `POST /lessons` assigns the next position; `position` in a request body is a 422.
- **Content test** (`tests/unit/test_fr17_phase1_content.py`, local): volume bounds, `source` and `## Key points` present, volatile facts dated.
- **CI step** "Seed content": the validator over `backend/seed/phase1` must exit 0; read with `scripts/ci-status.sh change/add-seed-content`.

## Out of scope

- Phases after Phase 1, and any other seed set. The format and importer allow more sets; only `phase1` is written.
- Pruning: lessons or cards removed from the files are reported by the import, not deleted or archived (deleting would hit review history). Edgar archives a lesson in the app if he wants it gone.
- An HTTP endpoint for importing, or importing from the phone. The import is an operator command on the mini PC.
- Image, YouTube and link lessons in the seed (the format accepts them; Phase 1 is text only). Explain-it-back, code and image-occlusion cards (#10 and later).
- Writing `position` or `seed_key` through the API (reordering lessons is a later change); the inbox flow (#9); FSRS scheduling and the session order (#3 decides how it uses `topics.position` / `lessons.position`).
- Fetching or checking external URLs in lessons during validation (no network in the sandbox or the validator).
- Laivavedys (`composeApp/`, `iosApp/`) — untouched.

## Changes during implementation

- **Importer warning (code review, 2026-12-01):** `ImportReport` gained `warnings`. The import lists lessons in a seeded topic that have no `seed_key` (for example a lesson created by hand before the first import, at the migration's default position 0), because they sort among the seeded lessons by `position`. They are reported, not changed.
- **Volatile-fact check widened (code review):** the patterns now accept a space or a hyphen (`Claude Sonnet 4.5` as well as `claude-sonnet-4-5`), and also cover `sonnet|opus|haiku|fable|mythos <digit>`, standalone `o<digit>`, `embedding-<digit>`, `/MTok` and `per million tokens`. Whole fenced code blocks are scanned too. The "Volatile facts are dated" scenario in `specs/content/spec.md` and `design.md` are updated to match.
- **Validator details (code review):** a file that is not UTF-8 is reported as `<path>:0: not valid UTF-8`. Reference-style links and bare URLs must also be `https://` (inline code is ignored). An explanation that is too long is reported on its `Why:` line. A `source` already rejected by the API's URL rule gets no second https error.

**Approved:** auto (spec-reviewer Ready), 2026-12-01
