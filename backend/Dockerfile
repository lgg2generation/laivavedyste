# Learn to Unlock backend: runs migrations, then the API on container port 8000.
FROM python:3.12-slim

COPY --from=ghcr.io/astral-sh/uv:0.5.11 /uv /bin/uv

ENV UV_COMPILE_BYTECODE=1 \
    UV_LINK_MODE=copy \
    UV_PYTHON_DOWNLOADS=never \
    UV_PROJECT_ENVIRONMENT=/app/.venv \
    PYTHONUNBUFFERED=1 \
    PATH="/app/.venv/bin:$PATH"

WORKDIR /app

# Dependencies first, so code changes don't reinstall them.
COPY pyproject.toml ./
RUN uv sync --no-dev --no-install-project

COPY alembic.ini ./
COPY alembic ./alembic
COPY src ./src
# Seed content for `python -m learn_backend.seeding import seed/phase1` (FR-17).
COPY seed ./seed
# News sources the worker syncs into the `sources` table (FR-20).
COPY sources.json ./
RUN uv sync --no-dev

RUN useradd --system --uid 10001 --no-create-home --shell /usr/sbin/nologin learn
USER learn

EXPOSE 8000
CMD ["sh", "-c", "alembic upgrade head && exec uvicorn learn_backend.main:create_app --factory --host 0.0.0.0 --port 8000"]
