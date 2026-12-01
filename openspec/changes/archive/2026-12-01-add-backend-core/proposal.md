# Change: add-backend-core

## Why

Every later backend change (FSRS sessions, seed content, sync, news pipeline) needs somewhere to store lessons and cards and a safe way for the phone to reach it. The backend runs on Edgar's mini PC and must be reachable from the phone only over Tailscale, with a per-device token, and with no provider keys anywhere near the app. This change lays that foundation: the content schema, a CRUD API over it, auth, the Docker setup, and a CI job that is the only place backend code can be run (the agent sandbox has no PyPI access).

## What changes

- New `backend/` Python project managed by `uv`: FastAPI, SQLAlchemy 2 (sync, psycopg 3), Alembic, Pydantic v2 at the API edge, ruff, pytest. `backend/CLAUDE.md` holds the backend conventions.
- Postgres schema (Alembic revision `0001`): `topics`, `lessons`, `cards`, `reviews` with the enums and FSRS state columns in `design.md`. The `card_type` enum already lists the later types (explain-it-back, code, image occlusion); the API accepts only `recall` and `multiple_choice` for now.
- CRUD API for topics, lessons and cards with per-type validation (FR-03, FR-04). Card FSRS fields are read-only here; scheduling and `POST /reviews` are change #3.
- Bearer-token auth on every route except `GET /health`; tokens are per device, stored in env as SHA-256 hashes and compared in constant time. A stdlib CLI mints a token.
- `backend/docker-compose.yml` (api + postgres) publishing the API only on `${TAILSCALE_IP}:8000` and Postgres not at all; `backend/Dockerfile`; `backend/.env.example` committed, `.env` ignored.
- Stdlib-only checks under `scripts/`: JUnit XML → `::error::` annotations, compose binding check, provider-key scan, each with `unittest` tests.
- CI job **Backend tests** in `.github/workflows/build.yml`: Postgres 16 service, `astral-sh/setup-uv`, `uv sync`, Alembic up/down/up, `pytest` (failures as annotations), `ruff check` (GitHub output format), image build, compose binding check, provider-key scan.

## Requirement IDs

- FR-03 Lessons (text/image/YouTube clip/link) grouped by topic; topic + lesson CRUD — `specs/content/spec.md`
- FR-04 Cards (recall, MCQ; schema ready for later types) with read-only FSRS state; reviews table — `specs/content/spec.md`
- NFR-02 No provider keys or provider calls in the app — `specs/backend/spec.md`
- NFR-03 Backend listens only on the Tailscale interface; every request carries a bearer token — `specs/backend/spec.md`
- SEC-02 Secrets only in env; `.env` never committed — `specs/backend/spec.md`

Topics are covered under FR-03 (every lesson belongs to one topic); the `reviews` table and the FSRS state columns under FR-04 (a card's review history and scheduling state). No new IDs.

## Test seams

- **HTTP API** through FastAPI's `TestClient` against the CI Postgres service: status codes, JSON fields, `WWW-Authenticate` header. Tests in `backend/tests/api/`.
- **Database** through a SQLAlchemy session on the migrated schema: inserted rows, defaults, constraint errors (`IntegrityError`). Tests in `backend/tests/db/`.
- **Pure stdlib functions**, runnable locally with `cd backend && python3 -m pytest tests/unit`: `learn_backend.config.load_settings(env)`, `learn_backend.auth.parse_tokens(raw)` / `verify_token(presented, tokens)`, `learn_backend.content_rules.lesson_errors(fields)` / `card_errors(fields)`.
- **Scripts** (stdlib, `unittest`, run locally with `cd scripts && python3 -m unittest discover -s tests`): `junit_annotations.py`, `check_compose_binding.py`, `check_no_provider_keys.py`, each as a function plus a `main()` exit code.
- **CI job** `Backend tests`: Alembic up/down/up, `docker build`, `docker compose config` binding check. Read with `scripts/ci-status.sh change/add-backend-core`.

- **Session override:** API tests replace the `learn_backend.db.get_session` dependency with a session on the test's rolled-back connection. API tests set up data through the API, except rows no endpoint can create yet (a `reviews` row for "Delete a card" → 409), which they insert through the same `db_session` fixture.

Tests never reach into private helpers of routers or the ORM.

## Out of scope

- FSRS scheduling, `GET /session/today`, `POST /reviews` and writing to `reviews` or the card FSRS columns (change #3 `add-fsrs-sessions`; it may add a `step` column for py-fsrs).
- Seed content and an import command (#4). Sessions/unlocks/sources tables (#3, #7, #9). Inbox approve/archive flow and `POST /ingest` (#9). LLM module and provider keys (#9, NFR-01).
- Card types `explain_back`, `code`, `image_occlusion` in the API (enum values only), build tasks, image uploads (media are URLs), Mermaid.
- Pagination, search, many-to-many tags, user accounts, web admin, TLS (Tailscale encrypts the link).
- Compose `restart: unless-stopped` and other operational tuning (log rotation, backups); Edgar can add them when he deploys.
- Markdown/HTML sanitisation of `body_md`: it is stored as given; the app changes that render it (#6, #8) own sanitising.
- Running the stack on the mini PC and Tailscale setup: Edgar does that by hand (`.env` from `.env.example`, `docker compose up -d`).
- A committed `uv.lock`: it cannot be generated in the sandbox; versions are pinned in `pyproject.toml` and Edgar can add the lock later.
- Laivavedys (`composeApp/`, `iosApp/`) — untouched. The existing `Android APK` and `iOS app` jobs are unchanged.

## Changes during implementation

No spec delta changed. Implementation details that differ from or add to `design.md`:

- **Test helpers:** pytest runs with `--import-mode=importlib` and `pythonpath = ["src", "tests"]`; the shared rolled-back DB fixtures live in `tests/dbfixtures.py` and API constants (CI token) in `tests/apihelpers.py`, imported by `tests/db/conftest.py` and `tests/api/conftest.py`. `tests/unit/` still imports only the stdlib.
- **CI annotations:** besides `junit_annotations.py junit.xml`, a `--log FILE --title T` mode turns the tail of any step's output into one `::error::`, and `scripts/annotated.sh "<title>" <cmd>` wraps the uv sync, Alembic, image, compose and provider-key steps with it, so every red step is readable through `ci-status.sh`. If pytest fails without failed test cases (crash, usage error), the log tail is annotated instead.
- **Drift check:** `tests/db/test_fr04_schema.py` also compares the migrated schema with the ORM metadata (`alembic.autogenerate.compare_metadata`), so models and revision 0001 cannot drift apart.
- **Small API bounds not in the design:** topic `position` 0..2^31-1, slug ≤ 80 chars, URLs ≤ 2048, `body_md` ≤ 200k, card text ≤ 20k, option ≤ 500 chars, clip seconds within int32 (keeps out-of-range input a 422 instead of a DB error). `PATCH /cards/{id}` also refuses `lesson_id` (moving cards between lessons is not in scope). Explicit `null` for a non-nullable field in a PATCH is a 422.
- **Compose/image:** the `api` service waits for the `db` healthcheck; the image copies `uv` 0.5.11 from `ghcr.io/astral-sh/uv` and runs as uid 10001. `.env.example` asks for a letters-and-digits Postgres password because it is placed in `DATABASE_URL`.
- `setup-uv` caches on `backend/pyproject.toml` (no `uv.lock` yet).
- **Review fixes (security):** the bearer check moved into a pure-ASGI middleware, `learn_backend.guard.RequestGuard` (stdlib, unit-tested locally). It answers 401 before the body is read, so a malformed body without a token is 401, not 422. Every path except `GET /health` now needs a token, which makes `/docs`, `/redoc`, `/openapi.json` and unknown paths 401 without a token (404 with one). It also caps request bodies at 1 MiB (413; 400 for a malformed `Content-Length`). The router-level dependency stays as a second line of defence. The NFR-03 delta was updated: requirement text, "API docs are not served", plus new scenarios "Token is checked before the body is read" and "Oversized request body".
- **Review nits:** `.gitignore` also ignores `.env.*` (keeping `!.env.example`). Under `learnApp/` the provider-key scan now matches any `…ANTHROPIC|OPENAI|CLAUDE…_[API_]KEY` name and the `x-api-key` header, not only the two exact names. `.env.example` says `TAILSCALE_IP` must be the 100.x tailnet address, never `0.0.0.0`.
- **Review fixes (code):** API tests open a fresh session per request on the test's rolled-back connection (`dbfixtures.session_override`), so a missing commit fails a test. `cards.options` and `reviews.llm_grade` use `JSONB(none_as_null=True)`, so Python `None` is SQL `NULL`, not JSON `null` (tested in SQL). A foreign-key violation at commit (referenced row deleted meanwhile) is a 422 on `topic_id` / `lesson_id`. Multiple-choice options and answer are compared stripped. Routers share `errors.get_or_404`. The compose check requires `api` to publish exactly `{8000}`.

- Security re-check: websocket upgrades without a valid token are closed with code 1008 in the ASGI guard before reaching the app (no websocket routes exist).

**Approved:** auto (spec-reviewer Ready), 2026-12-01
