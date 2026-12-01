"""FSRS-6 scheduler: a stdlib port of py-fsrs 6.3.4 (FR-02).

Follows py-fsrs's `Scheduler.review_card` with its defaults except fuzzing
(off). The rules are listed in `design.md` of change `add-fsrs-scheduling`;
the Kotlin port in the app follows the same list. CI checks this module
against py-fsrs itself (`tests/oracle/`) and the shared fixture
`tests/fixtures/fsrs_cases.json`.

Our state model differs from py-fsrs in three ways: a `new` card is py-fsrs's
Learning state at step 0 without stability or difficulty; `reps` counts every
review; `lapses` counts Again on a card in `review`.
"""

import math
from dataclasses import dataclass, replace
from datetime import UTC, datetime, timedelta
from typing import Final

FSRS_VERSION: Final = "6.3.4"

PARAMETERS: Final[tuple[float, ...]] = (
    0.212,
    1.2931,
    2.3065,
    8.2956,
    6.4133,
    0.8334,
    3.0194,
    0.001,
    1.8722,
    0.1666,
    0.796,
    1.4835,
    0.0614,
    0.2629,
    1.6483,
    0.6014,
    1.8729,
    0.5425,
    0.0912,
    0.0658,
    0.1542,
)
DESIRED_RETENTION: Final = 0.9
LEARNING_STEPS: Final = (timedelta(minutes=1), timedelta(minutes=10))
RELEARNING_STEPS: Final = (timedelta(minutes=10),)
MAXIMUM_INTERVAL_DAYS: Final = 36500

STABILITY_MIN: Final = 0.001
MIN_DIFFICULTY: Final = 1.0
MAX_DIFFICULTY: Final = 10.0

DECAY: Final = -PARAMETERS[20]
FACTOR: Final = 0.9 ** (1 / DECAY) - 1

# Answers faster than this are stored with `too_fast` (FR-07 decides what counts).
MIN_COUNTED_DURATION_MS: Final = 3000

AGAIN, HARD, GOOD, EASY = 1, 2, 3, 4
STATES: Final = frozenset({"new", "learning", "review", "relearning"})


@dataclass(frozen=True)
class FsrsCard:
    state: str  # "new" | "learning" | "review" | "relearning"
    step: int | None
    stability: float | None
    difficulty: float | None
    due: datetime  # aware, UTC
    last_review: datetime | None
    reps: int
    lapses: int


def _clamp_stability(stability: float) -> float:
    return max(stability, STABILITY_MIN)


def _clamp_difficulty(difficulty: float) -> float:
    return min(max(difficulty, MIN_DIFFICULTY), MAX_DIFFICULTY)


def _initial_stability(rating: int) -> float:
    return _clamp_stability(PARAMETERS[rating - 1])


def _initial_difficulty(rating: int, *, clamp: bool) -> float:
    difficulty = PARAMETERS[4] - (math.e ** (PARAMETERS[5] * (rating - 1))) + 1
    return _clamp_difficulty(difficulty) if clamp else difficulty


def _next_difficulty(difficulty: float, rating: int) -> float:
    delta_difficulty = -(PARAMETERS[6] * (rating - 3))
    damped = difficulty + (10.0 - difficulty) * delta_difficulty / 9.0
    easy = _initial_difficulty(EASY, clamp=False)
    return _clamp_difficulty(PARAMETERS[7] * easy + (1 - PARAMETERS[7]) * damped)


def _short_term_stability(stability: float, rating: int) -> float:
    increase = (math.e ** (PARAMETERS[17] * (rating - 3 + PARAMETERS[18]))) * (
        stability ** -PARAMETERS[19]
    )
    if rating in (HARD, GOOD, EASY):
        increase = max(increase, 1.0)
    return _clamp_stability(stability * increase)


def _next_forget_stability(difficulty: float, stability: float, retrievability: float) -> float:
    long_term = (
        PARAMETERS[11]
        * (difficulty ** -PARAMETERS[12])
        * (((stability + 1) ** (PARAMETERS[13])) - 1)
        * (math.e ** ((1 - retrievability) * PARAMETERS[14]))
    )
    short_term = stability / (math.e ** (PARAMETERS[17] * PARAMETERS[18]))
    return min(long_term, short_term)


def _next_recall_stability(
    difficulty: float, stability: float, retrievability: float, rating: int
) -> float:
    hard_penalty = PARAMETERS[15] if rating == HARD else 1
    easy_bonus = PARAMETERS[16] if rating == EASY else 1
    return stability * (
        1
        + (math.e ** (PARAMETERS[8]))
        * (11 - difficulty)
        * (stability ** -PARAMETERS[9])
        * ((math.e ** ((1 - retrievability) * PARAMETERS[10])) - 1)
        * hard_penalty
        * easy_bonus
    )


def _next_stability(
    difficulty: float, stability: float, retrievability: float, rating: int
) -> float:
    if rating == AGAIN:
        result = _next_forget_stability(difficulty, stability, retrievability)
    else:
        result = _next_recall_stability(difficulty, stability, retrievability, rating)
    return _clamp_stability(result)


def _retrievability(stability: float, last_review: datetime, now: datetime) -> float:
    elapsed_days = max(0, (now - last_review).days)
    return (1 + FACTOR * elapsed_days / stability) ** DECAY


def raw_interval_days(stability: float) -> float:
    """Interval in days before rounding (the fixture tags exact .5 values as `half-even`)."""
    return (stability / FACTOR) * ((DESIRED_RETENTION ** (1 / DECAY)) - 1)


def _next_interval_days(stability: float) -> int:
    # round() is round-half-even: 4.5 -> 4 (Kotlin: Math.rint).
    return min(max(round(raw_interval_days(stability)), 1), MAXIMUM_INTERVAL_DAYS)


def _hard_step(steps: tuple[timedelta, ...], step: int) -> timedelta:
    if step == 0 and len(steps) == 1:
        return steps[0] * 1.5
    if step == 0 and len(steps) >= 2:
        return (steps[0] + steps[1]) / 2.0
    return steps[step]


def _step_transition(
    steps: tuple[timedelta, ...], step: int, rating: int, stability: float
) -> tuple[str | None, int | None, timedelta]:
    """Learning/relearning: (graduated state or None to stay, new step, interval)."""
    graduate = ("review", None, timedelta(days=_next_interval_days(stability)))
    if not steps or (step >= len(steps) and rating in (HARD, GOOD, EASY)):
        return graduate
    if rating == AGAIN:
        return None, 0, steps[0]
    if rating == HARD:
        return None, step, _hard_step(steps, step)
    if rating == GOOD:
        if step + 1 == len(steps):
            return graduate
        return None, step + 1, steps[step + 1]
    return graduate


def review_card(card: FsrsCard, rating: int, reviewed_at: datetime) -> FsrsCard:
    """Apply one review. `reviewed_at` must be timezone-aware; it is converted to UTC."""
    if reviewed_at.tzinfo is None or reviewed_at.utcoffset() is None:
        raise ValueError("reviewed_at must be timezone-aware")
    if isinstance(rating, bool) or rating not in (AGAIN, HARD, GOOD, EASY):
        raise ValueError("rating must be 1, 2, 3 or 4")
    if card.state not in STATES:
        raise ValueError(f"unknown card state {card.state!r}")
    now = reviewed_at.astimezone(UTC)

    state = "learning" if card.state == "new" else card.state
    step = 0 if card.state == "new" else card.step
    stability, difficulty = card.stability, card.difficulty
    days_since = (now - card.last_review).days if card.last_review is not None else None

    if stability is None or difficulty is None:
        if state != "learning":
            raise ValueError(f"a {state} card needs stability and difficulty")
        stability = _initial_stability(rating)
        difficulty = _initial_difficulty(rating, clamp=True)
    elif days_since is not None and days_since < 1:
        stability = _short_term_stability(stability, rating)
        difficulty = _next_difficulty(difficulty, rating)
    else:
        if card.last_review is None:
            raise ValueError("a card with stability needs last_review")
        r = _retrievability(stability, card.last_review, now)
        stability = _next_stability(difficulty, stability, r, rating)
        difficulty = _next_difficulty(difficulty, rating)

    if state == "review":
        if rating == AGAIN and RELEARNING_STEPS:
            new_state, new_step, interval = "relearning", 0, RELEARNING_STEPS[0]
        else:
            new_state, new_step = "review", None
            interval = timedelta(days=_next_interval_days(stability))
    else:
        if step is None:
            raise ValueError(f"a {state} card needs a step")
        steps = LEARNING_STEPS if state == "learning" else RELEARNING_STEPS
        graduated, new_step, interval = _step_transition(steps, step, rating, stability)
        new_state = graduated or state

    return replace(
        card,
        state=new_state,
        step=new_step,
        stability=stability,
        difficulty=difficulty,
        due=now + interval,
        last_review=now,
        reps=card.reps + 1,
        lapses=card.lapses + (1 if card.state == "review" and rating == AGAIN else 0),
    )
