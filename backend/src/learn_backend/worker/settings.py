"""Worker and grader settings from env (stdlib only, FR-13, FR-23, SEC-02).

The API's `config.load_settings` reads none of these: only the worker and the
grader need the provider, and each requires only its own roles' model variables.
Errors name the variable, never its value.
"""

from collections.abc import Mapping
from dataclasses import dataclass, field
from typing import TYPE_CHECKING

from learn_backend.config import ConfigError
from learn_backend.llm.settings import LlmSettings, load_llm_settings

if TYPE_CHECKING:
    from learn_backend.pipeline.process import PipelineSettings

# (default, low, high)
INTERVAL_HOURS = (6, 1, 24)
MAX_ITEMS_PER_RUN = (20, 1, 100)
MAX_TOKENS_PER_RUN = (300_000, 1_000, 5_000_000)
MAX_TOKENS_PER_DAY = (1_000_000, 1_000, 20_000_000)
GRADE_MAX_TOKENS_PER_DAY = (200_000, 1_000, 5_000_000)
GRADE_POLL_SECONDS = (1, 1, 10)


@dataclass(frozen=True)
class WorkerSettings:
    database_url: str = field(repr=False)
    llm: LlmSettings
    interval_hours: int = INTERVAL_HOURS[0]
    max_items_per_run: int = MAX_ITEMS_PER_RUN[0]
    max_tokens_per_run: int = MAX_TOKENS_PER_RUN[0]
    max_tokens_per_day: int = MAX_TOKENS_PER_DAY[0]

    @property
    def interval_seconds(self) -> int:
        return self.interval_hours * 3600

    @property
    def pipeline(self) -> "PipelineSettings":
        # Imported here: pipeline.process needs SQLAlchemy, these settings are stdlib.
        from learn_backend.pipeline.process import PipelineSettings

        return PipelineSettings(
            max_items_per_run=self.max_items_per_run,
            max_tokens_per_run=self.max_tokens_per_run,
            max_tokens_per_day=self.max_tokens_per_day,
        )


def _whole_number(env: Mapping[str, str], name: str, bounds: tuple[int, int, int]) -> int:
    default, low, high = bounds
    raw = env.get(name, "").strip()
    if not raw:
        return default
    # ASCII digits only: int() would also accept "+5", "1_0" and non-Latin digits.
    if not (raw.isascii() and raw.isdigit()) or not low <= int(raw) <= high:
        raise ConfigError(f"{name} must be a whole number from {low} to {high}")
    return int(raw)


def load_worker_settings(env: Mapping[str, str]) -> WorkerSettings:
    database_url = env.get("DATABASE_URL", "").strip()
    if not database_url:
        raise ConfigError("DATABASE_URL is missing or empty")
    return WorkerSettings(
        database_url=database_url,
        llm=load_llm_settings(env, ("score", "draft")),
        interval_hours=_whole_number(env, "PIPELINE_INTERVAL_HOURS", INTERVAL_HOURS),
        max_items_per_run=_whole_number(env, "PIPELINE_MAX_ITEMS_PER_RUN", MAX_ITEMS_PER_RUN),
        max_tokens_per_run=_whole_number(env, "PIPELINE_MAX_TOKENS_PER_RUN", MAX_TOKENS_PER_RUN),
        max_tokens_per_day=_whole_number(env, "PIPELINE_MAX_TOKENS_PER_DAY", MAX_TOKENS_PER_DAY),
    )


@dataclass(frozen=True)
class GraderSettings:
    """The `grader` process (FR-23): role `grade` only, its own daily token cap."""

    database_url: str = field(repr=False)
    llm: LlmSettings
    max_tokens_per_day: int = GRADE_MAX_TOKENS_PER_DAY[0]
    poll_seconds: int = GRADE_POLL_SECONDS[0]


def load_grader_settings(env: Mapping[str, str]) -> GraderSettings:
    database_url = env.get("DATABASE_URL", "").strip()
    if not database_url:
        raise ConfigError("DATABASE_URL is missing or empty")
    return GraderSettings(
        database_url=database_url,
        llm=load_llm_settings(env, ("grade",)),
        max_tokens_per_day=_whole_number(env, "GRADE_MAX_TOKENS_PER_DAY", GRADE_MAX_TOKENS_PER_DAY),
        poll_seconds=_whole_number(env, "GRADE_POLL_SECONDS", GRADE_POLL_SECONDS),
    )
