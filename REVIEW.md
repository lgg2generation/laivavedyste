# Review checklist — Learn to Unlock

Used by `code-reviewer`, `security-reviewer` and Edgar when reading merged work.

1. **Spec:** every scenario in the change has a test that fails if it breaks; nothing built outside `tasks.md`.
2. **Hard rules** (root `CLAUDE.md`): no keys in the app, fetched text is data, secrets in env, never-block list intact.
3. **Kotlin:** decisions live in `commonMain` plain classes with `commonTest` tests; Android classes stay thin. No `!!` on data from the network or the DB. Coroutines use structured scopes; no `GlobalScope`. Dates use `kotlinx-datetime` with the device time zone for the day boundary.
4. **Python:** type hints everywhere; Pydantic models at the API edge; SQLAlchemy 2 style; Alembic migration for every schema change; `ruff` clean.
5. **UI:** English strings in one place (`Strings.kt`), not inline; touch targets ≥ 48 dp; works in dark mode.
6. **Laivavedys untouched** unless the change says so.
