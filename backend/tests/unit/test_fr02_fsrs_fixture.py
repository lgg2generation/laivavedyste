"""FR-02: the shared FSRS fixture matches the port, covers every path, and is not hand-edited."""

import importlib.util
import json
import math
from datetime import UTC, datetime
from pathlib import Path
from types import ModuleType
from typing import Any

import pytest

from learn_backend.scheduler import FsrsCard, review_card

FIXTURES = Path(__file__).resolve().parent.parent / "fixtures"
FIXTURE = json.loads((FIXTURES / "fsrs_cases.json").read_text(encoding="utf-8"))
CASES = FIXTURE["cases"]
FLOAT_FIELDS = ("stability", "difficulty")
REQUIRED_KINDS = (
    *[
        f"{state} rating-{rating}"
        for state in ("new", "learning", "review", "relearning")
        for rating in (1, 2, 3, 4)
    ],
    "short-term",
    "long-term",
    "early",
    "overdue-100d",
    "max-interval",
    "step-guard",
    "half-even",
)


def _time(value: str | None) -> datetime | None:
    if value is None:
        return None
    return datetime.strptime(value, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=UTC)


def _card(data: dict[str, Any]) -> FsrsCard:
    return FsrsCard(
        state=data["state"],
        step=data["step"],
        stability=data["stability"],
        difficulty=data["difficulty"],
        due=_time(data["due"]),
        last_review=_time(data["last_review"]),
        reps=data["reps"],
        lapses=data["lapses"],
    )


def _generator() -> ModuleType:
    spec = importlib.util.spec_from_file_location("gen_fsrs_cases", FIXTURES / "gen_fsrs_cases.py")
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _close(a: object, b: object) -> bool:
    if isinstance(a, float) or isinstance(b, float):
        return (
            isinstance(a, int | float)
            and isinstance(b, int | float)
            and math.isclose(a, b, rel_tol=0, abs_tol=1e-9)
        )
    if isinstance(a, dict) and isinstance(b, dict):
        return a.keys() == b.keys() and all(_close(a[k], b[k]) for k in a)
    if isinstance(a, list) and isinstance(b, list):
        return len(a) == len(b) and all(_close(x, y) for x, y in zip(a, b, strict=True))
    return a == b


@pytest.mark.parametrize("case", CASES, ids=[c["name"] for c in CASES])
def test_fr02_backend_matches_the_shared_fixture(case: dict[str, Any]) -> None:
    result = review_card(_card(case["card"]), case["rating"], _time(case["reviewed_at"]))
    expected = _card(case["expected"])

    for field in ("state", "step", "due", "last_review", "reps", "lapses"):
        assert getattr(result, field) == getattr(expected, field), (case["name"], field)
    for field in FLOAT_FIELDS:
        assert math.isclose(
            getattr(result, field), getattr(expected, field), rel_tol=0, abs_tol=1e-9
        ), (case["name"], field)


def test_fr02_fixture_covers_every_path() -> None:
    present: set[str] = set()
    for case in CASES:
        kinds = set(case["kinds"])
        present |= kinds
        state = case["card"]["state"]
        present |= {f"{state} {kind}" for kind in kinds if kind.startswith("rating")}

    missing = [kind for kind in REQUIRED_KINDS if kind not in present]
    assert missing == [], f"fixture lacks cases of kind: {missing}"


def test_fr02_fixture_kinds_are_true() -> None:
    gen = _generator()
    for case in CASES:
        card = _card(case["card"])
        reviewed_at = _time(case["reviewed_at"])
        result = review_card(card, case["rating"], reviewed_at)
        assert case["kinds"] == gen.kinds(card, case["rating"], reviewed_at, result), case["name"]


def test_fr02_fixture_is_what_the_generator_produces() -> None:
    regenerated = json.loads(json.dumps(_generator().build()))

    assert [c["name"] for c in regenerated["cases"]] == [c["name"] for c in CASES]
    assert _close(regenerated, FIXTURE)


def test_fr02_fixture_settings_match_the_port() -> None:
    assert FIXTURE["fsrs_version"] == "6.3.4"
    assert len(FIXTURE["parameters"]) == 21
    assert FIXTURE["desired_retention"] == 0.9
    assert FIXTURE["learning_steps_s"] == [60, 600]
    assert FIXTURE["relearning_steps_s"] == [600]
    assert FIXTURE["maximum_interval_days"] == 36500
