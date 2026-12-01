# backend/ — Learn to Unlock API

FastAPI + Postgres 16. Runs in Docker on Edgar's mini PC, published only on the Tailscale address.

## Conventions

- **uv** manages the project (`uv sync`, `uv run …`). Pin dependencies with `~=` in `pyproject.toml`; no `uv.lock` yet (the agent sandbox has no PyPI).
- Exception: `fsrs` (py-fsrs) is pinned with `==` in the dev group: it is only the CI oracle for `fsrs_cases.json`, and a new version means regenerating that fixture.
- **SQLAlchemy 2 style**: `Mapped[...]` / `mapped_column`, `select()`, sync sessions with psycopg 3. No legacy `Query` API.
- **Alembic for every schema change.** One revision per change, with a working `downgrade()`; CI runs upgrade → downgrade base → upgrade.
- **Pydantic v2 at the API edge only.** Request models use `extra="forbid"`; ORM objects never leave a router unconverted.
- **ruff** clean (`uv run ruff check`). Type hints everywhere.
- Seed content lives in `seed/<set>/` (FR-17). Check: `PYTHONPATH=src python3 -m learn_backend.seeding check seed/phase1`. Import on the mini PC, dry run first: `docker compose exec api python -m learn_backend.seeding import seed/phase1 --dry-run`, then without `--dry-run`.
- Secrets only from env (`config.load_settings`); never log tokens, hashes or `DATABASE_URL`.
- **Grader** (FR-24): compose service `grader` runs `python -m learn_backend.worker grade-loop` (`grading/run.py`); with `worker` it is the only holder of `ANTHROPIC_API_KEY`. The API only queues and reads `grades` and may import `grading.prompts`, never `grading.run`. Answer text never goes into logs or `llm_calls`.

## Tests

- `tests/unit/` — stdlib only, no conftest importing third-party packages. Runs in the sandbox: `python3 -m pytest tests/unit -q`.
- `tests/db/` — SQLAlchemy session on the migrated schema (CI Postgres service), rolled back per test.
- `tests/api/` — FastAPI `TestClient`; `get_session` is overridden to open a fresh session per request on the test's rolled-back connection (`dbfixtures.session_override`), so a route that forgets to commit fails its test. Seed rows the API can't create through `db_session` and commit them.
- Name tests after the requirement: `test_fr03_create_text_lesson`.
- Full suite: `uv sync && uv run pytest` (needs `DATABASE_URL` pointing at a migrated Postgres).
