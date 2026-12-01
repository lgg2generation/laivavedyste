"""Import a validated seed set through a SQLAlchemy session (FR-17).

`import_seed` upserts topics (by slug), lessons and cards (by seed key) in the
caller's transaction and never commits. It writes a row only when one of its
content fields differs, sets a lesson's status only when creating it, and never
touches FSRS columns or reviews. Rows of the set that are no longer in the
files are reported, not deleted.
"""

from dataclasses import dataclass, field
from typing import Any, Literal

from sqlalchemy import select
from sqlalchemy.orm import Session

from learn_backend.models import (
    Card,
    CardType,
    Lesson,
    LessonStatus,
    LessonType,
    Topic,
    TopicKind,
)
from learn_backend.seeding.format import SeedCard, SeedLesson, SeedSet, SeedTopic

Outcome = Literal["created", "updated", "unchanged"]


@dataclass
class Counts:
    created: int = 0
    updated: int = 0
    unchanged: int = 0

    def add(self, outcome: Outcome) -> None:
        setattr(self, outcome, getattr(self, outcome) + 1)


@dataclass
class ImportReport:
    topics: Counts = field(default_factory=Counts)
    lessons: Counts = field(default_factory=Counts)
    cards: Counts = field(default_factory=Counts)
    not_in_seed: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)
    errors: list[str] = field(default_factory=list)

    def lines(self) -> list[str]:
        out = [
            f"{name}: {c.created} created, {c.updated} updated, {c.unchanged} unchanged"
            for name, c in (
                ("topics", self.topics),
                ("lessons", self.lessons),
                ("cards", self.cards),
            )
        ]
        out += [f"not in seed: {key}" for key in self.not_in_seed]
        out += [f"warning: {message}" for message in self.warnings]
        out += [f"error: {message}" for message in self.errors]
        return out


class SeedImportError(Exception):
    def __init__(self, report: ImportReport) -> None:
        super().__init__("; ".join(report.errors))
        self.report = report


def _apply(row: Topic | Lesson | Card, values: dict[str, Any]) -> bool:
    """Set only the fields that differ; return whether anything changed."""
    changed = False
    for name, value in values.items():
        if getattr(row, name) != value:
            setattr(row, name, value)
            changed = True
    return changed


def _topic(session: Session, seed: SeedTopic, report: ImportReport) -> Topic:
    values = {"name": seed.name, "kind": TopicKind(seed.kind), "position": seed.position}
    topic = session.scalar(select(Topic).where(Topic.slug == seed.slug))
    if topic is None:
        topic = Topic(slug=seed.slug, **values)
        session.add(topic)
        report.topics.add("created")
    else:
        report.topics.add("updated" if _apply(topic, values) else "unchanged")
    return topic


def _lesson(
    session: Session, seed: SeedLesson, topic: Topic, report: ImportReport
) -> Lesson | None:
    values = {
        "topic_id": topic.id,
        "title": seed.title,
        "body_md": seed.body_md,
        "source_url": seed.source_url,
        "media_url": seed.media_url,
        "video_start_s": seed.video_start_s,
        "video_end_s": seed.video_end_s,
        "position": seed.position,
    }
    lesson = session.scalar(select(Lesson).where(Lesson.seed_key == seed.seed_key))
    if lesson is None:
        lesson = Lesson(
            seed_key=seed.seed_key,
            type=LessonType(seed.type),
            status=LessonStatus.active,
            **values,
        )
        session.add(lesson)
        report.lessons.add("created")
        return lesson
    if lesson.type != seed.type:
        report.errors.append(
            f"{seed.seed_key}: type is {lesson.type.value} in the database and {seed.type} in "
            "the seed; a lesson's type cannot change"
        )
        return None
    report.lessons.add("updated" if _apply(lesson, values) else "unchanged")
    return lesson


def _card(session: Session, seed: SeedCard, lesson: Lesson, report: ImportReport) -> None:
    values = {
        "prompt": seed.prompt,
        "answer": seed.answer,
        "options": seed.options,
        "explanation": seed.explanation,
    }
    card = session.scalar(select(Card).where(Card.seed_key == seed.seed_key))
    if card is None:
        session.add(
            Card(seed_key=seed.seed_key, lesson_id=lesson.id, type=CardType(seed.type), **values)
        )
        report.cards.add("created")
        return
    if card.type != seed.type:
        report.errors.append(
            f"{seed.seed_key}: type is {card.type.value} in the database and {seed.type} in "
            "the seed; a card's type cannot change"
        )
        return
    report.cards.add("updated" if _apply(card, values) else "unchanged")


def _not_in_seed(session: Session, seed_set: SeedSet) -> list[str]:
    prefix = f"{seed_set.name}/"
    lesson_keys = {lesson.seed_key for lesson in seed_set.lessons}
    card_keys = {card.seed_key for card in seed_set.cards}
    stored_lessons = session.scalars(
        select(Lesson.seed_key).where(Lesson.seed_key.startswith(prefix, autoescape=True))
    )
    stored_cards = session.scalars(
        select(Card.seed_key).where(Card.seed_key.startswith(prefix, autoescape=True))
    )
    missing = {key for key in stored_lessons if key is not None and key not in lesson_keys}
    missing |= {key for key in stored_cards if key is not None and key not in card_keys}
    return sorted(missing)


def _unseeded_lessons(session: Session, topics: list[Topic]) -> list[str]:
    """Lessons in a seeded topic without a seed key sort among the seeded ones by position."""
    slugs = {topic.id: topic.slug for topic in topics}
    lessons = session.scalars(
        select(Lesson)
        .where(Lesson.topic_id.in_(slugs), Lesson.seed_key.is_(None))
        .order_by(Lesson.position, Lesson.created_at, Lesson.id)
    )
    return [
        f"lesson {lesson.id} ({lesson.title!r}) in topic {slugs[lesson.topic_id]} has no seed "
        f"key; it sorts at position {lesson.position} among the seeded lessons"
        for lesson in lessons
    ]


def _run(session: Session, seed_set: SeedSet) -> ImportReport:
    report = ImportReport()
    topics = {seed.slug: _topic(session, seed, report) for seed in seed_set.topics}
    session.flush()
    lessons: list[tuple[SeedLesson, Lesson]] = []
    for seed in seed_set.lessons:
        lesson = _lesson(session, seed, topics[seed.topic], report)
        if lesson is not None:
            lessons.append((seed, lesson))
    session.flush()
    for seed, lesson in lessons:
        for card in seed.cards:
            _card(session, card, lesson, report)
    session.flush()
    report.not_in_seed = _not_in_seed(session, seed_set)
    report.warnings = _unseeded_lessons(session, list(topics.values()))
    return report


def import_seed(session: Session, seed_set: SeedSet, dry_run: bool = False) -> ImportReport:
    """Upsert `seed_set` in the caller's transaction; raise SeedImportError on any error.

    The caller commits or rolls back. With `dry_run` the writes are made inside a
    savepoint that is rolled back before returning, so only the report remains.
    """
    savepoint = session.begin_nested() if dry_run else None
    try:
        report = _run(session, seed_set)
    except BaseException:
        if savepoint is not None:
            savepoint.rollback()
        raise
    if savepoint is not None:
        savepoint.rollback()
    if report.errors:
        raise SeedImportError(report)
    return report
