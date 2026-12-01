# Design: add-backend-core

## Layout

```
backend/
  CLAUDE.md               conventions (uv, SQLAlchemy 2, Alembic, Pydantic at the edge, ruff)
  pyproject.toml          project "learn-backend", Python 3.12, pinned deps, ruff + pytest config
  Dockerfile  docker-compose.yml  .env.example
  alembic.ini  alembic/versions/0001_content_schema.py
  src/learn_backend/
    config.py             stdlib: load_settings(env) -> Settings
    auth.py               stdlib: parse_tokens, hash_token, verify_token
    tokens.py             stdlib CLI: python3 -m learn_backend.tokens new <device>
    content_rules.py      stdlib: lesson_errors(fields), card_errors(fields)
    db.py  models.py      SQLAlchemy 2 engine/session, mapped classes
    schemas.py            Pydantic v2 request/response models (extra="forbid")
    api/deps.py  api/topics.py  api/lessons.py  api/cards.py  main.py (create_app, /health)
  tests/unit/  tests/db/  tests/api/     unit = stdlib only, no conftest importing third-party
scripts/
  junit_annotations.py  check_compose_binding.py  check_no_provider_keys.py
  tests/test_*.py         unittest, stdlib only
```

`tests/unit/` must run with plain `python3 -m pytest` in the sandbox, so the only `conftest.py` that imports FastAPI/SQLAlchemy lives in `tests/api/` and `tests/db/`. `pyproject.toml` sets `[tool.pytest.ini_options] pythonpath = ["src"]`.

Sync SQLAlchemy with psycopg 3, not async: a single-user API, FastAPI runs sync handlers in its threadpool, and sync is simpler to test. No `uv.lock` yet (no PyPI in the sandbox); dependencies are pinned with `~=` in `pyproject.toml`.

## Data model

All primary keys are `uuid` with `server_default gen_random_uuid()`. UUIDs let change #5 create reviews offline on the phone with client-chosen ids and sync them idempotently. All foreign keys are `ON DELETE RESTRICT`: content is removed by setting a lesson to `archived`, not by deleting it, and review history is never lost. Every table except `reviews` has `created_at` and `updated_at` (`timestamptz not null default now()`, `updated_at` set on update).

### Enums (Postgres enum types)

| Type | Values |
|---|---|
| `topic_kind` | `phase`, `tag` |
| `lesson_type` | `text`, `image`, `youtube`, `link` |
| `lesson_status` | `inbox`, `active`, `archived` |
| `card_type` | `recall`, `multiple_choice`, `explain_back`, `code`, `image_occlusion` |
| `card_state` | `new`, `learning`, `review`, `relearning` |
| `answer_mode` | `typed`, `spoken`, `choice` |

The API accepts `card_type` values `recall` and `multiple_choice` only (`content_rules.SUPPORTED_CARD_TYPES`); the others exist so their changes need no enum migration.

### `topics`

| Column | Type | Notes |
|---|---|---|
| `id` | uuid PK | |
| `slug` | text not null unique | `^[a-z0-9]+(-[a-z0-9]+)*$`, e.g. `phase-3b`, `mcp` |
| `name` | text not null | 1–120 chars |
| `kind` | topic_kind not null | |
| `position` | int not null default 0 | sort order |

### `lessons`

| Column | Type | Notes |
|---|---|---|
| `id` | uuid PK | |
| `topic_id` | uuid not null FK topics | `PATCH` may change it; an unknown topic is 422 (body reference), not 404 |
| `type` | lesson_type not null | immutable after create |
| `title` | text not null | 1–200 chars |
| `body_md` | text null | required non-empty for `text` |
| `media_url` | text null | required http(s) for `image`; YouTube URL for `youtube` |
| `video_start_s` | int null | check ≥ 0; only for `youtube` |
| `video_end_s` | int null | check > `video_start_s` (or > 0); only for `youtube` |
| `source_url` | text null | required http(s) for `link`; optional for others |
| `status` | lesson_status not null default `inbox` | design doc: anything new waits in the inbox. `POST` accepts `inbox` or `active` (seed import, FR-17, needs `active`), anything else 422; `PATCH` accepts all three |

Index `(status, topic_id)`. DB checks cover the numeric ranges; the per-type rules live in `content_rules.lesson_errors` and are applied to the merged state on POST and PATCH.

YouTube URL = host `youtube.com`, `www.youtube.com`, `m.youtube.com` with `/watch?v=<id>`, or `youtu.be/<id>`; scheme https.

### `cards`

| Column | Type | Notes |
|---|---|---|
| `id` | uuid PK | |
| `lesson_id` | uuid not null FK lessons | |
| `type` | card_type not null | immutable after create |
| `prompt` | text not null | non-empty |
| `answer` | text null | required non-empty for `recall` and `multiple_choice` |
| `explanation` | text null | |
| `options` | jsonb null | `multiple_choice`: 2–6 distinct non-empty strings, `answer` is one of them; `recall`: must be null |
| `stability` | double precision null | FSRS; null until first review |
| `difficulty` | double precision null | FSRS; null until first review |
| `due` | timestamptz not null default now() | FSRS; new cards are due at creation |
| `state` | card_state not null default `new` | FSRS |
| `reps` | int not null default 0 | check ≥ 0 |
| `lapses` | int not null default 0 | check ≥ 0 |
| `last_review` | timestamptz null | |

Index `(due)` for the session query and `(lesson_id)`. The FSRS columns are returned by the API but not writable: request models use `extra="forbid"`, so a body containing `stability`, `due`, `state` etc. is a 422. Change #3 owns the scheduling logic and may map `card_state` to py-fsrs's `State` and add a `step` column.

### `reviews`

| Column | Type | Notes |
|---|---|---|
| `id` | uuid PK | client-supplied later for idempotent sync |
| `card_id` | uuid not null FK cards | |
| `rating` | smallint not null | check 1–4 (Again, Hard, Good, Easy) |
| `reviewed_at` | timestamptz not null | |
| `duration_ms` | int not null | check ≥ 0 (FR-07 uses it later) |
| `answer_mode` | answer_mode null | |
| `answer_text` | text null | |
| `llm_grade` | jsonb null | explain-it-back (#10) |
| `created_at` | timestamptz not null default now() | |

Index `(card_id, reviewed_at)`. No API in this change.

The migration's `downgrade()` drops the tables and enum types, so `alembic downgrade base` leaves an empty schema; CI runs up → down → up.

## API

JSON, no trailing slashes. Status codes: 201 + body on create, 200 on read/update, 204 on delete, 401 bad/missing token, 404 unknown id in the path, 409 unique-slug clash or delete blocked by a reference, 422 validation (including an unknown `topic_id`/`lesson_id` in a body).

| Route | Notes |
|---|---|
| `GET /health` | no auth; `{"status": "ok"}` |
| `POST/GET /topics`, `GET/PATCH/DELETE /topics/{id}` | list ordered by `position`, then `slug` |
| `POST/GET /lessons`, `GET/PATCH/DELETE /lessons/{id}` | list filters `status`, `topic_id`; ordered by `created_at` |
| `POST/GET /cards`, `GET/PATCH/DELETE /cards/{id}` | list filter `lesson_id`; ordered by `created_at` |

FastAPI's `/docs`, `/redoc` and `/openapi.json` are disabled (`docs_url=None` etc.) so nothing unauthenticated describes the API.

## Auth (NFR-03)

- One token per device. `API_TOKENS` env = comma-separated `device:sha256hex` pairs, e.g. `pixel8:9f86d0…`. Only hashes live on the server, so a leaked `.env` does not leak usable tokens.
- `python3 -m learn_backend.tokens new pixel8` prints a fresh `secrets.token_urlsafe(32)` token (for the phone) and the `pixel8:<hash>` line (for `.env`).
- `verify_token(presented, tokens)` hashes the presented token and compares it with `hmac.compare_digest` against every configured hash without stopping early; returns the device name or `None`.
- A pure-ASGI middleware, `learn_backend.guard.RequestGuard`, checks the token for every request except `GET /health` before any body byte is read (unknown paths, `/docs` etc. are 401 without a token), and answers 413 for a declared `Content-Length` over 1 MiB or a streamed body that passes 1 MiB (400 for a malformed length). In addition, a router-level dependency on every router except `/health` reads `Authorization: Bearer <token>`. Missing, wrong scheme or unknown token → 401 with `WWW-Authenticate: Bearer` and body `{"detail": "unauthorized"}`. The token never appears in logs or error bodies.
- `load_settings(env)` raises `ConfigError` naming the variable when `DATABASE_URL` or `API_TOKENS` is missing, empty or malformed; `create_app()` calls it, so the container fails at start instead of running open.

## Binding (NFR-03) and secrets (SEC-02)

- Inside the container uvicorn listens on `0.0.0.0:8000` (container network only). The compose file publishes it as `"${TAILSCALE_IP:?set TAILSCALE_IP in backend/.env}:8000:8000"`, so the host port exists only on the Tailscale address and compose refuses to start without it. The `db` service publishes no ports.
- The image uses `WORKDIR /app` (code, `alembic/` and the venv live under it) and runs as a non-root user.
- The api container runs `alembic upgrade head` then uvicorn. Postgres data lives in a named volume.
- `backend/.env.example` lists `TAILSCALE_IP`, `POSTGRES_PASSWORD`, `API_TOKENS` with placeholder values. Root `.gitignore` gains `.env` and `**/.env` with `!.env.example`.
- `scripts/check_compose_binding.py` reads `docker compose config --format json` on stdin and fails unless: every published port of every service has a `host_ip` equal to `$TAILSCALE_IP`, `api` publishes 8000, and `db` publishes nothing.
- `scripts/check_no_provider_keys.py [root]` scans git-tracked files and fails on provider key shapes (`\bsk-ant-…`, `\bsk-proj-…`, `\bsk-` + 40+ chars; the generic pattern is anchored with `\b`) anywhere except `scripts/tests/fixtures/`, and on provider hosts or key names (`api.anthropic.com`, `api.openai.com`, `ANTHROPIC_API_KEY`, `OPENAI_API_KEY`) under `learnApp/` (NFR-02). A missing `learnApp/` is fine.

## CI job "Backend tests"

Added as a separate `backend:` job at the end of `build.yml` (the `add-learn-app-shell` change also edits this file; a separate block keeps the merge trivial).

```yaml
backend:
  name: Backend tests
  runs-on: ubuntu-latest
  services:
    postgres:
      image: postgres:16
      env: { POSTGRES_USER: learn, POSTGRES_PASSWORD: learn, POSTGRES_DB: learn }
      ports: ["5432:5432"]
      options: >-
        --health-cmd "pg_isready -U learn" --health-interval 5s --health-timeout 5s --health-retries 10
  env:
    DATABASE_URL: postgresql+psycopg://learn:learn@localhost:5432/learn
    API_TOKENS: ci:<sha256 of a fixed test token, also in tests/api/conftest.py>
  defaults: { run: { working-directory: backend } }
  steps:
    - checkout; astral-sh/setup-uv (python-version 3.12)
    - Script tests:   (working-directory: scripts) python3 -m unittest discover -s tests
    - uv sync
    - Migrations:     uv run alembic upgrade head && uv run alembic downgrade base && uv run alembic upgrade head
    - Tests:          uv run pytest --junitxml=junit.xml || { python3 ../scripts/junit_annotations.py junit.xml --prefix backend/; exit 1; }
    - Lint:           uv run ruff check --output-format=github
    - Image:          echo SECRET_MARKER=1 > .env && docker build -t learn-backend . \
                        && docker run --rm learn-backend sh -c '! grep -rqs SECRET_MARKER /app && ! find / -xdev -name .env 2>/dev/null | grep -q .'; rc=$?; rm -f .env; exit $rc
                      (backend/.dockerignore excludes .env, .venv, tests caches)
    - Compose:        TAILSCALE_IP=100.100.100.100 POSTGRES_PASSWORD=x API_TOKENS=ci:<hash> docker compose config --format json | python3 ../scripts/check_compose_binding.py
                      and: env -u TAILSCALE_IP docker compose config must exit non-zero
    - Provider keys:  python3 ../scripts/check_no_provider_keys.py ..
```

`junit_annotations.py` reads the JUnit XML and prints one `::error file=<prefix><path>,line=<n>,title=<test name>::<message>` per failed or errored test case. The file and line come from the last `tests/...py:<n>:` location in the failure text, falling back to the test case's `file`/`line` attributes (`junit_family = "xunit1"`, line + 1). Following the workflow-command rules, the message escapes `%`, `\r`, `\n` as `%25`, `%0D`, `%0A`, and property values (`file`, `title`) additionally escape `:` and `,` as `%3A` and `%2C`, so parametrised names like `test_protected[GET:/topics]` survive. These lines are what `scripts/ci-status.sh` shows without auth.

Tests share one database. The seam for API tests is a FastAPI dependency override of `learn_backend.db.get_session`, bound to the same rolled-back connection as the `db_session` fixture; API tests may seed rows the API cannot create yet (e.g. a `reviews` row for "Delete a card" → 409) through that fixture. the DB/API fixtures run each test inside a transaction (connection-level `begin()` + session bound with `join_transaction_mode="create_savepoint"`) and roll it back, so tests don't see each other's rows.
