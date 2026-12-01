"""FR-17: importing a seed set through a database session (never commits)."""

from datetime import UTC, datetime
from pathlib import Path

import pytest
from sqlalchemy import func, select, update
from sqlalchemy.orm import Session

from learn_backend.models import (
    Card,
    CardState,
    Lesson,
    LessonStatus,
    LessonType,
    Review,
    Topic,
    TopicKind,
)
from learn_backend.seeding.importer import SeedImportError, import_seed
from seedhelpers import BUDGET_CARD, edited_copy, load

OLD = datetime(2020, 1, 1, tzinfo=UTC)


def _count(session: Session, model: type) -> int:
    return session.scalar(select(func.count()).select_from(model)) or 0


def _counts(session: Session) -> tuple[int, int, int]:
    return _count(session, Topic), _count(session, Lesson), _count(session, Card)


def _card(session: Session, seed_key: str) -> Card:
    card = session.scalar(select(Card).where(Card.seed_key == seed_key))
    assert card is not None
    return card


def _lesson(session: Session, seed_key: str) -> Lesson:
    lesson = session.scalar(select(Lesson).where(Lesson.seed_key == seed_key))
    assert lesson is not None
    return lesson


def test_fr17_import_creates_active_lessons_in_seed_order(db_session: Session) -> None:
    report = import_seed(db_session, load())
    db_session.flush()

    assert _counts(db_session) == (1, 3, 10)
    lessons = db_session.scalars(select(Lesson).order_by(Lesson.position)).all()
    assert [lesson.position for lesson in lessons] == [1, 2, 3]
    assert {lesson.status for lesson in lessons} == {LessonStatus.active}
    assert [lesson.seed_key for lesson in lessons] == [
        "fixture/tokens",
        "fixture/context",
        "fixture/sampling",
    ]
    by_id = {lesson.id: lesson for lesson in lessons}
    for card in db_session.scalars(select(Card)):
        assert card.seed_key is not None
        assert card.seed_key.startswith(f"{by_id[card.lesson_id].seed_key}/")
        assert (card.state, card.reps) == (CardState.new, 0)
    mcq = _card(db_session, "fixture/tokens/ratio")
    assert (mcq.options, mcq.answer) == (["250", "750", "3000"], "750")
    assert (report.topics.created, report.lessons.created, report.cards.created) == (1, 3, 10)


def test_fr17_a_hand_made_topic_is_adopted(db_session: Session) -> None:
    topic = Topic(slug="phase-1", name="Phase 1", kind=TopicKind.phase, position=9)
    db_session.add(topic)
    db_session.commit()

    report = import_seed(db_session, load())
    db_session.flush()

    topics = db_session.scalars(select(Topic).where(Topic.slug == "phase-1")).all()
    assert len(topics) == 1
    assert topics[0].id == topic.id
    assert (topics[0].name, topics[0].position) == (
        "Phase 1: LLM fundamentals and API engineering",
        1,
    )
    assert {lesson.topic_id for lesson in db_session.scalars(select(Lesson))} == {topic.id}
    assert (report.topics.created, report.topics.updated) == (0, 1)


def test_fr17_reimport_creates_no_duplicates_and_changes_nothing(db_session: Session) -> None:
    import_seed(db_session, load())
    db_session.flush()
    after_first = _counts(db_session)
    for model in (Topic, Lesson, Card):
        db_session.execute(update(model).values(updated_at=OLD))
    db_session.expire_all()

    report = import_seed(db_session, load())
    db_session.flush()
    db_session.expire_all()

    assert _counts(db_session) == after_first
    for kind in (report.topics, report.lessons, report.cards):
        assert (kind.created, kind.updated) == (0, 0)
    assert (report.topics.unchanged, report.lessons.unchanged, report.cards.unchanged) == (1, 3, 10)
    for model in (Topic, Lesson, Card):
        assert set(db_session.scalars(select(model.updated_at))) == {OLD}


def test_fr17_reimport_applies_edits_and_keeps_progress(
    db_session: Session, tmp_path: Path
) -> None:
    import_seed(db_session, load())
    db_session.flush()
    card = _card(db_session, "fixture/tokens/token-unit")
    card.stability, card.reps, card.state = 5.0, 2, CardState.review
    review = Review(card_id=card.id, rating=3, reviewed_at=OLD, duration_ms=4200)
    db_session.add(review)
    lesson = _lesson(db_session, "fixture/tokens")
    lesson.status = LessonStatus.archived
    db_session.flush()

    edited = edited_copy(
        tmp_path,
        {
            "01-tokens.md": [
                ("A: Tokens\n", "A: Tokens (not words)\n"),
                ("title: Tokens", "title: Tokens 101"),
            ]
        },
    )
    report = import_seed(db_session, load(edited))
    db_session.flush()
    db_session.expire_all()

    card = _card(db_session, "fixture/tokens/token-unit")
    assert card.answer == "Tokens (not words)"
    assert (card.stability, card.reps, card.state) == (5.0, 2, CardState.review)
    stored_review = db_session.get(Review, review.id)
    assert stored_review is not None
    assert (stored_review.card_id, stored_review.rating) == (card.id, 3)
    lesson = _lesson(db_session, "fixture/tokens")
    assert (lesson.title, lesson.status) == ("Tokens 101", LessonStatus.archived)
    assert (report.lessons.updated, report.cards.updated) == (1, 1)
    assert (report.topics.created, report.lessons.created, report.cards.created) == (0, 0, 0)


def test_fr17_rows_removed_from_the_files_are_reported_not_deleted(
    db_session: Session, tmp_path: Path
) -> None:
    import_seed(db_session, load())
    db_session.flush()

    edited = edited_copy(tmp_path, {"02-context.md": [(BUDGET_CARD, "\n")]})
    report = import_seed(db_session, load(edited))
    db_session.flush()

    assert _card(db_session, "fixture/context/budget") is not None
    assert report.not_in_seed == ["fixture/context/budget"]
    assert _count(db_session, Card) == 10


def test_fr17_a_lesson_type_change_is_an_error(db_session: Session, tmp_path: Path) -> None:
    import_seed(db_session, load())
    db_session.flush()

    edited = edited_copy(
        tmp_path, {"01-tokens.md": [("title: Tokens\n", "title: Tokens\ntype: link\n")]}
    )
    with pytest.raises(SeedImportError) as raised:
        import_seed(db_session, load(edited))

    assert any(
        "fixture/tokens" in error and "type" in error for error in raised.value.report.errors
    )


def test_fr17_unseeded_lessons_in_a_seeded_topic_are_reported(db_session: Session) -> None:
    import_seed(db_session, load())
    db_session.flush()
    topic = db_session.scalar(select(Topic).where(Topic.slug == "phase-1"))
    assert topic is not None
    manual = Lesson(topic_id=topic.id, type=LessonType.text, title="My notes", body_md="# Notes")
    db_session.add(manual)
    db_session.flush()

    report = import_seed(db_session, load())

    assert len(report.warnings) == 1
    assert str(manual.id) in report.warnings[0]
    assert "position 0" in report.warnings[0]
    assert any(line.startswith("warning: ") for line in report.lines())


def test_fr17_import_creates_an_explain_card(db_session: Session, tmp_path: Path) -> None:
    answer = "k" * 400
    prompt = "Explain, as to a colleague, why prices are per token."
    folder = edited_copy(
        tmp_path,
        {
            "01-tokens.md": [
                (
                    "Why: About 0.75 words per token.",
                    "Why: About 0.75 words per token.\n\n"
                    f"### explain why-tokens\nQ: {prompt}\nA: {answer}",
                )
            ]
        },
    )

    import_seed(db_session, load(folder))
    db_session.flush()

    card = _card(db_session, "fixture/tokens/why-tokens")
    assert (card.type.value, card.prompt, card.answer, card.options, card.state) == (
        "explain_back",
        prompt,
        answer,
        None,
        CardState.new,
    )
