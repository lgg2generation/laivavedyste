"""Generate the shared FSRS fixture `fsrs_cases.json` from the stdlib port (FR-02).

Run from `backend/`:
    PYTHONPATH=src python3 tests/fixtures/gen_fsrs_cases.py > tests/fixtures/fsrs_cases.json

Deterministic: hand-built input cards plus chains (a new card reviewed through a
fixed rating/gap sequence, each step one case). CI checks every case against
py-fsrs 6.3.4 (`tests/oracle/`); the Kotlin port in the app reads the same file.
"""

import json
import sys
from datetime import UTC, datetime, timedelta
from typing import Any

from learn_backend import scheduler
from learn_backend.scheduler import FsrsCard, review_card

AT = datetime(2026, 12, 1, 6, 0, tzinfo=UTC)
RATING_NAMES = {1: "again", 2: "hard", 3: "good", 4: "easy"}

# (name, rating/gap sequence): gap is the time since the previous review.
CHAINS: list[tuple[str, list[tuple[int, timedelta]]]] = [
    (
        "steady",
        [
            (3, timedelta(0)),
            (3, timedelta(minutes=10)),
            (3, timedelta(days=2)),
            (4, timedelta(days=9)),
            (3, timedelta(days=40)),
        ],
    ),
    (
        "lapse",
        [
            (3, timedelta(0)),
            (3, timedelta(minutes=10)),
            (3, timedelta(days=3)),
            (1, timedelta(days=12)),
            (2, timedelta(minutes=10)),
            (3, timedelta(minutes=15)),
            (3, timedelta(days=1)),
        ],
    ),
    (
        "struggle",
        [
            (1, timedelta(0)),
            (1, timedelta(minutes=1)),
            (2, timedelta(minutes=1)),
            (3, timedelta(minutes=5, seconds=30)),
            (2, timedelta(minutes=10)),
            (3, timedelta(hours=20)),
            (1, timedelta(days=2)),
            (1, timedelta(minutes=10)),
            (4, timedelta(minutes=10)),
        ],
    ),
    (
        "easy-then-cram",
        [
            (4, timedelta(0)),
            (3, timedelta(hours=1)),
            (2, timedelta(hours=2)),
            (1, timedelta(hours=3)),
            (3, timedelta(days=200)),
        ],
    ),
]


def _card(state: str, **fields: Any) -> FsrsCard:
    base: dict[str, Any] = {
        "state": state,
        "step": None,
        "stability": None,
        "difficulty": None,
        "due": AT,
        "last_review": None,
        "reps": 0,
        "lapses": 0,
    }
    base.update(fields)
    return FsrsCard(**base)


def _hand_built() -> list[tuple[str, FsrsCard, datetime]]:
    """(name prefix, input card, reviewed_at); each is reviewed with every rating."""
    return [
        ("new", _card("new", due=AT - timedelta(hours=1)), AT),
        (
            "learning-step0-1min",
            _card(
                "learning",
                step=0,
                stability=0.212,
                difficulty=6.4133,
                due=AT,
                last_review=AT - timedelta(minutes=1),
                reps=1,
            ),
            AT,
        ),
        (
            "learning-step1-2d",
            _card(
                "learning",
                step=1,
                stability=2.3065,
                difficulty=2.118103970459016,
                due=AT - timedelta(days=2) + timedelta(minutes=10),
                last_review=AT - timedelta(days=2),
                reps=1,
            ),
            AT,
        ),
        (
            # Step past the configured steps (e.g. after a steps change): Hard/Good/Easy
            # graduate, Again restarts at step 0.
            "learning-step2-guard",
            _card(
                "learning",
                step=2,
                stability=3.0,
                difficulty=5.0,
                due=AT,
                last_review=AT - timedelta(days=1),
                reps=2,
            ),
            AT,
        ),
        (
            "review-10d",
            _card(
                "review",
                stability=10.0,
                difficulty=5.0,
                due=AT,
                last_review=AT - timedelta(days=10),
                reps=4,
            ),
            AT,
        ),
        (
            "review-2h",
            _card(
                "review",
                stability=4.5,
                difficulty=7.25,
                due=AT + timedelta(days=4),
                last_review=AT - timedelta(hours=2),
                reps=3,
                lapses=1,
            ),
            AT,
        ),
        (
            "review-early-3d",
            _card(
                "review",
                stability=20.0,
                difficulty=3.5,
                due=AT + timedelta(days=17),
                last_review=AT - timedelta(days=3),
                reps=5,
            ),
            AT,
        ),
        (
            "review-overdue-110d",
            _card(
                "review",
                stability=6.0,
                difficulty=6.0,
                due=AT - timedelta(days=110),
                last_review=AT - timedelta(days=116),
                reps=3,
            ),
            AT,
        ),
        (
            "review-huge",
            _card(
                "review",
                stability=90000.0,
                difficulty=1.5,
                due=AT,
                last_review=AT - timedelta(days=3000),
                reps=12,
            ),
            AT,
        ),
        (
            "relearning-10min",
            _card(
                "relearning",
                step=0,
                stability=1.3919869729546932,
                difficulty=8.341762369296838,
                due=AT,
                last_review=AT - timedelta(minutes=10),
                reps=5,
                lapses=1,
            ),
            AT,
        ),
        (
            "relearning-3d",
            _card(
                "relearning",
                step=0,
                stability=2.0,
                difficulty=9.5,
                due=AT - timedelta(days=3) + timedelta(minutes=10),
                last_review=AT - timedelta(days=3),
                reps=7,
                lapses=2,
            ),
            AT,
        ),
    ]


def _time(value: datetime | None) -> str | None:
    if value is None:
        return None
    if value.microsecond:
        raise ValueError(f"fixture times must be whole seconds: {value!r}")
    return value.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def card_json(card: FsrsCard) -> dict[str, Any]:
    return {
        "state": card.state,
        "step": card.step,
        "stability": card.stability,
        "difficulty": card.difficulty,
        "due": _time(card.due),
        "last_review": _time(card.last_review),
        "reps": card.reps,
        "lapses": card.lapses,
    }


def kinds(card: FsrsCard, rating: int, reviewed_at: datetime, result: FsrsCard) -> list[str]:
    found = [card.state, f"rating-{rating}"]
    if card.last_review is not None:
        short = (reviewed_at - card.last_review).days < 1
        found.append("short-term" if short else "long-term")
    if card.state == "review" and card.due - reviewed_at >= timedelta(days=1):
        found.append("early")
    if reviewed_at - card.due > timedelta(days=100):
        found.append("overdue-100d")
    if result.due - reviewed_at == timedelta(days=scheduler.MAXIMUM_INTERVAL_DAYS):
        found.append("max-interval")
    steps = {"learning": scheduler.LEARNING_STEPS, "relearning": scheduler.RELEARNING_STEPS}
    if card.state in steps and card.step is not None and card.step >= len(steps[card.state]):
        found.append("step-guard")
    if result.state == "review" and result.stability is not None:
        raw = scheduler.raw_interval_days(result.stability)
        if raw % 1 == 0.5 and 1 <= raw <= scheduler.MAXIMUM_INTERVAL_DAYS:
            found.append("half-even")
    return found


def _case(name: str, card: FsrsCard, rating: int, reviewed_at: datetime) -> dict[str, Any]:
    result = review_card(card, rating, reviewed_at)
    return {
        "name": name,
        "kinds": kinds(card, rating, reviewed_at, result),
        "card": card_json(card),
        "rating": rating,
        "reviewed_at": _time(reviewed_at),
        "expected": card_json(result),
    }


def build() -> dict[str, Any]:
    cases: list[dict[str, Any]] = []
    for prefix, card, reviewed_at in _hand_built():
        for rating, rating_name in RATING_NAMES.items():
            cases.append(_case(f"{prefix}-{rating_name}", card, rating, reviewed_at))
    for chain_name, steps in CHAINS:
        card = _card("new", due=AT)
        at = AT
        for index, (rating, gap) in enumerate(steps, start=1):
            at += gap
            cases.append(_case(f"chain-{chain_name}-{index}", card, rating, at))
            card = review_card(card, rating, at)
    names = [case["name"] for case in cases]
    if len(names) != len(set(names)):
        raise ValueError("duplicate case names")
    return {
        "fsrs_version": scheduler.FSRS_VERSION,
        "parameters": list(scheduler.PARAMETERS),
        "desired_retention": scheduler.DESIRED_RETENTION,
        "learning_steps_s": [int(s.total_seconds()) for s in scheduler.LEARNING_STEPS],
        "relearning_steps_s": [int(s.total_seconds()) for s in scheduler.RELEARNING_STEPS],
        "maximum_interval_days": scheduler.MAXIMUM_INTERVAL_DAYS,
        "cases": cases,
    }


def main() -> None:
    json.dump(build(), sys.stdout, indent=2)
    sys.stdout.write("\n")


if __name__ == "__main__":
    main()
