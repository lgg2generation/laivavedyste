"""FR-02: the shared fixture and the stdlib port agree with py-fsrs itself (CI only).

Imports `fsrs` at module level on purpose: a missing dev dependency must fail
the run, never skip it.
"""

import importlib.metadata
import json
import math
import random
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

import fsrs
import fsrs.scheduler
import pytest

from learn_backend import scheduler as port
from learn_backend.scheduler import FsrsCard, review_card

FIXTURE = json.loads(
    (Path(__file__).resolve().parent.parent / "fixtures" / "fsrs_cases.json").read_text(
        encoding="utf-8"
    )
)
CASES = FIXTURE["cases"]
SEED = 20261201
AT = datetime(2026, 12, 1, 6, 0, tzinfo=UTC)

TO_PY_FSRS = {
    "new": fsrs.State.Learning,
    "learning": fsrs.State.Learning,
    "review": fsrs.State.Review,
    "relearning": fsrs.State.Relearning,
}
FROM_PY_FSRS = {
    fsrs.State.Learning: "learning",
    fsrs.State.Review: "review",
    fsrs.State.Relearning: "relearning",
}


def _time(value: str | None) -> datetime | None:
    if value is None:
        return None
    return datetime.strptime(value, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=UTC)


def _py_card(card: dict[str, Any]) -> fsrs.Card:
    return fsrs.Card(
        card_id=1,
        state=TO_PY_FSRS[card["state"]],
        step=0 if card["state"] == "new" else card["step"],
        stability=card["stability"],
        difficulty=card["difficulty"],
        due=card["due"],
        last_review=card["last_review"],
    )


def _fields(card: FsrsCard) -> dict[str, Any]:
    return {
        "state": card.state,
        "step": card.step,
        "stability": card.stability,
        "difficulty": card.difficulty,
        "due": card.due,
        "last_review": card.last_review,
    }


def _py_fields(card: fsrs.Card) -> dict[str, Any]:
    return {
        "state": FROM_PY_FSRS[card.state],
        "step": card.step,
        "stability": card.stability,
        "difficulty": card.difficulty,
        "due": card.due,
        "last_review": card.last_review,
    }


def _assert_same(ours: dict[str, Any], theirs: dict[str, Any], label: str) -> None:
    for field in ("state", "step", "due", "last_review"):
        assert ours[field] == theirs[field], (label, field, ours[field], theirs[field])
    for field in ("stability", "difficulty"):
        assert math.isclose(ours[field], theirs[field], rel_tol=0, abs_tol=1e-6), (
            label,
            field,
            ours[field],
            theirs[field],
        )


@pytest.fixture(scope="module")
def py_scheduler() -> fsrs.Scheduler:
    return fsrs.Scheduler(enable_fuzzing=False)


def test_fr02_oracle_is_the_pinned_py_fsrs_version() -> None:
    assert importlib.metadata.version("fsrs") == FIXTURE["fsrs_version"] == port.FSRS_VERSION


def test_fr02_fixture_settings_are_py_fsrs_defaults(py_scheduler: fsrs.Scheduler) -> None:
    assert tuple(FIXTURE["parameters"]) == tuple(fsrs.scheduler.DEFAULT_PARAMETERS)
    assert tuple(py_scheduler.parameters) == tuple(port.PARAMETERS)
    assert py_scheduler.desired_retention == FIXTURE["desired_retention"]
    assert [s.total_seconds() for s in py_scheduler.learning_steps] == FIXTURE["learning_steps_s"]
    assert [s.total_seconds() for s in py_scheduler.relearning_steps] == FIXTURE[
        "relearning_steps_s"
    ]
    assert py_scheduler.maximum_interval == FIXTURE["maximum_interval_days"]


@pytest.mark.parametrize("case", CASES, ids=[c["name"] for c in CASES])
def test_fr02_fixture_agrees_with_py_fsrs(
    case: dict[str, Any], py_scheduler: fsrs.Scheduler
) -> None:
    card = {
        **case["card"],
        "due": _time(case["card"]["due"]),
        "last_review": _time(case["card"]["last_review"]),
    }
    expected = {
        **case["expected"],
        "due": _time(case["expected"]["due"]),
        "last_review": _time(case["expected"]["last_review"]),
    }

    result, _ = py_scheduler.review_card(
        _py_card(card), fsrs.Rating(case["rating"]), _time(case["reviewed_at"])
    )

    _assert_same(expected, _py_fields(result), case["name"])


def _sequences() -> list[list[tuple[int, int]]]:
    """200 seeded sequences of (rating 1-4, gap 0 s-120 days), 1-12 reviews each."""
    rng = random.Random(SEED)
    return [
        [(rng.randint(1, 4), rng.randint(0, 120 * 86400)) for _ in range(rng.randint(1, 12))]
        for _ in range(200)
    ]


SEQUENCES = _sequences()


@pytest.mark.parametrize("index", range(200))
def test_fr02_random_sequences_agree_with_py_fsrs(index: int, py_scheduler: fsrs.Scheduler) -> None:
    sequence = SEQUENCES[index]
    ours = FsrsCard(
        state="new",
        step=None,
        stability=None,
        difficulty=None,
        due=AT,
        last_review=None,
        reps=0,
        lapses=0,
    )
    theirs = fsrs.Card(card_id=1, state=fsrs.State.Learning, step=0, due=AT)
    at = AT

    for number, (rating, gap_s) in enumerate(sequence, start=1):
        at += timedelta(seconds=gap_s)
        ours = review_card(ours, rating, at)
        theirs, _ = py_scheduler.review_card(theirs, fsrs.Rating(rating), at)
        _assert_same(_fields(ours), _py_fields(theirs), f"sequence {index} review {number}")
