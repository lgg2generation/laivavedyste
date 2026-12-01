"""FR-02: the stdlib FSRS-6 port (py-fsrs 6.3.4 behaviour) at function level."""

from datetime import UTC, datetime, timedelta, timezone

import pytest

from learn_backend.scheduler import FsrsCard, review_card

AT = datetime(2026, 12, 1, 6, 0, tzinfo=UTC)


def _new() -> FsrsCard:
    return FsrsCard(
        state="new",
        step=None,
        stability=None,
        difficulty=None,
        due=AT - timedelta(hours=1),
        last_review=None,
        reps=0,
        lapses=0,
    )


def _review_card() -> FsrsCard:
    return FsrsCard(
        state="review",
        step=None,
        stability=10.0,
        difficulty=5.0,
        due=AT,
        last_review=AT - timedelta(days=10),
        reps=4,
        lapses=0,
    )


def test_fr02_new_card_rated_good_enters_learning() -> None:
    card = review_card(_new(), 3, datetime(2026, 12, 1, 8, 0, tzinfo=timezone(timedelta(hours=2))))

    assert (card.state, card.step, card.reps, card.lapses) == ("learning", 1, 1, 0)
    assert card.stability == pytest.approx(2.3065, abs=1e-12)
    assert card.difficulty == pytest.approx(2.1181, abs=1e-4)
    assert card.last_review == AT
    assert card.last_review.utcoffset() == timedelta(0)
    assert card.due == AT + timedelta(minutes=10)


def test_fr02_new_card_rated_hard_or_again_stays_on_the_first_step() -> None:
    hard = review_card(_new(), 2, AT)
    again = review_card(_new(), 1, AT)

    assert (hard.state, hard.step) == ("learning", 0)
    assert (again.state, again.step) == ("learning", 0)
    assert hard.due == AT + timedelta(minutes=5, seconds=30)
    assert hard.stability == pytest.approx(1.2931, abs=1e-12)
    assert again.due == AT + timedelta(minutes=1)
    assert again.stability == pytest.approx(0.212, abs=1e-12)
    assert again.difficulty == pytest.approx(6.4133, abs=1e-12)


def test_fr02_new_card_rated_easy_graduates() -> None:
    card = review_card(_new(), 4, AT)

    assert (card.state, card.step) == ("review", None)
    assert card.stability == pytest.approx(8.2956, abs=1e-12)
    assert card.difficulty == pytest.approx(1.0, abs=1e-12)
    assert card.due == AT + timedelta(days=8)


def test_fr02_again_sends_a_review_card_to_relearning() -> None:
    card = review_card(_review_card(), 1, AT)

    assert (card.state, card.step, card.reps, card.lapses) == ("relearning", 0, 5, 1)
    assert card.due == AT + timedelta(minutes=10)
    assert card.stability == pytest.approx(1.3920, abs=1e-4)
    assert card.difficulty == pytest.approx(8.341762369296838, abs=1e-9)


def test_fr02_better_ratings_give_longer_intervals() -> None:
    results = {rating: review_card(_review_card(), rating, AT) for rating in (2, 3, 4)}

    assert {r: (c.due - AT).days for r, c in results.items()} == {2: 23, 3: 32, 4: 51}
    assert {c.state for c in results.values()} == {"review"}
    assert {c.lapses for c in results.values()} == {0}
    assert {c.step for c in results.values()} == {None}


def test_fr02_relearning_card_graduates_on_good() -> None:
    lapsed = review_card(_review_card(), 1, AT)
    later = lapsed.last_review + timedelta(minutes=10)

    card = review_card(lapsed, 3, later)

    assert (card.state, card.step) == ("review", None)
    assert card.due >= later + timedelta(days=1)
    assert card.lapses == 1


def test_fr02_learning_card_graduates_after_the_last_step() -> None:
    first = review_card(_new(), 3, AT)
    second = review_card(first, 3, AT + timedelta(minutes=10))

    assert (second.state, second.step, second.reps) == ("review", None, 2)


def test_fr02_relearning_hard_on_the_only_step_waits_one_and_a_half_steps() -> None:
    lapsed = review_card(_review_card(), 1, AT)

    card = review_card(lapsed, 2, AT + timedelta(minutes=10))

    assert (card.state, card.step) == ("relearning", 0)
    assert card.due == AT + timedelta(minutes=25)


def test_fr02_short_term_hard_never_shrinks_stability() -> None:
    # Same-day review: Hard/Good/Easy growth is clamped at >= 1, Again is not.
    learning = review_card(_new(), 1, AT)
    hard = review_card(learning, 2, AT + timedelta(minutes=1))
    again = review_card(learning, 1, AT + timedelta(minutes=1))

    assert hard.stability >= learning.stability
    assert again.stability < learning.stability


def test_fr02_maximum_interval_is_36500_days() -> None:
    huge = FsrsCard(
        state="review",
        step=None,
        stability=1_000_000.0,
        difficulty=1.0,
        due=AT,
        last_review=AT - timedelta(days=30),
        reps=10,
        lapses=0,
    )

    assert review_card(huge, 4, AT).due == AT + timedelta(days=36500)


def test_fr02_naive_reviewed_at_is_rejected() -> None:
    with pytest.raises(ValueError, match="timezone"):
        review_card(_new(), 3, datetime(2026, 12, 1, 6, 0))


@pytest.mark.parametrize("rating", [0, 5])
def test_fr02_rating_out_of_range_is_rejected(rating: int) -> None:
    with pytest.raises(ValueError, match="rating"):
        review_card(_new(), rating, AT)


def _with(**fields: object) -> FsrsCard:
    base = _review_card()
    return FsrsCard(**{**base.__dict__, **fields})


@pytest.mark.parametrize(
    "card",
    [
        _with(state="graduated"),
        _with(stability=None),
        _with(state="relearning", step=0, difficulty=None),
        _with(state="learning", step=None),
        _with(state="relearning", step=None),
        _with(last_review=None),
    ],
    ids=[
        "unknown-state",
        "review-no-s",
        "relearning-no-d",
        "learning-no-step",
        "relearning-no-step",
        "s-without-last-review",
    ],
)
def test_fr02_inconsistent_card_is_rejected(card: FsrsCard) -> None:
    with pytest.raises(ValueError):
        review_card(card, 3, AT)


def test_fr02_bool_rating_is_rejected() -> None:
    with pytest.raises(ValueError, match="rating"):
        review_card(_new(), True, AT)
