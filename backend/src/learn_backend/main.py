"""App factory: `uvicorn learn_backend.main:create_app --factory`."""

import os
from collections.abc import AsyncIterator, Mapping
from contextlib import asynccontextmanager

from fastapi import FastAPI

from learn_backend.api import cards, lessons, topics
from learn_backend.config import load_settings
from learn_backend.db import make_engine, make_session_factory


def create_app(env: Mapping[str, str] | None = None) -> FastAPI:
    """Build the app. Raises ConfigError (no value echoed) when env is incomplete."""
    settings = load_settings(os.environ if env is None else env)
    engine = make_engine(settings.database_url)

    @asynccontextmanager
    async def lifespan(_: FastAPI) -> AsyncIterator[None]:
        yield
        engine.dispose()

    app = FastAPI(
        title="Learn to Unlock backend",
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
        lifespan=lifespan,
    )
    app.state.settings = settings
    app.state.session_factory = make_session_factory(engine)

    @app.get("/health")
    def health() -> dict[str, str]:
        return {"status": "ok"}

    app.include_router(topics.router)
    app.include_router(lessons.router)
    app.include_router(cards.router)
    return app
