# backend/ — Learn to Unlock API

FastAPI + Postgres 16. Runs in Docker on Edgar's mini PC, published only on the Tailscale address.

## Conventions

- **uv** manages the project (`uv sync`, `uv run …`). Pin dependencies with `~=` in `pyproject.toml`; no `uv.lock` yet (the agent sandbox has no PyPI).
- **SQLAlchemy 2 style**: `Mapped[...]` / `mapped_column`, `select()`, sync sessions with psycopg 3. No legacy `Query` API.
- **Alembic for every schema change.** One revision per change, with a working `downgrade()`; CI runs upgrade → downgrade base → upgrade.
- **Pydantic v2 at the API edge only.** Request models use `extra="forbid"`; ORM objects never leave a router unconverted.
- **ruff** clean (`uv run ruff check`). Type hints everywhere.
- Secrets only from env (`config.load_settings`); never log tokens, hashes or `DATABASE_URL`.

## Tests

- `tests/unit/` — stdlib only, no conftest importing third-party packages. Runs in the sandbox: `python3 -m pytest tests/unit -q`.
- `tests/db/` — SQLAlchemy session on the migrated schema (CI Postgres service), rolled back per test.
- `tests/api/` — FastAPI `TestClient` with `get_session` overridden onto the same rolled-back connection.
- Name tests after the requirement: `test_fr03_create_text_lesson`.
- Full suite: `uv sync && uv run pytest` (needs `DATABASE_URL` pointing at a migrated Postgres).
