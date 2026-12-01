"""FR-13: a pipeline run turns queued items into inbox lessons (main path).

Driven through `run_once` with the FakeProvider and a fake fetch on the
rolled-back session; observed through rows and the provider's call records.
"""

from datetime import UTC, datetime

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from learn_backend.models import (
    Card,
    CardState,
    IngestItem,
    IngestOrigin,
    IngestStatus,
    Lesson,
    LessonStatus,
    LessonType,
    Topic,
    TopicKind,
)
from pipelinehelpers import (
    FakeFetch,
    add_item,
    add_topic,
    article_html,
    page,
    provider,
    run,
    score,
    valid_draft,
    words,
)


def _lessons(session: Session) -> list[Lesson]:
    return list(session.scalars(select(Lesson)))


def _cards(session: Session, lesson: Lesson) -> list[Card]:
    return list(session.scalars(select(Card).where(Card.lesson_id == lesson.id)))


def test_fr13_a_relevant_article_becomes_an_inbox_lesson(db_session: Session) -> None:
    topic = add_topic(db_session, "phase-1")
    item = add_item(db_session, "https://example.com/mcp")
    fake = provider(score(8, "MCP spec change", "phase-1"), valid_draft(cards=4))

    run(db_session, fake)

    db_session.refresh(item)
    assert item.status == IngestStatus.drafted
    assert (item.relevance, item.reason) == (8, "MCP spec change")
    assert item.lesson_id is not None
    assert item.processed_at is not None
    lesson = db_session.get(Lesson, item.lesson_id)
    assert lesson is not None
    assert lesson.type == LessonType.text
    assert lesson.status == LessonStatus.inbox
    assert lesson.source_url == "https://example.com/mcp"
    assert lesson.topic_id == topic.id
    assert lesson.title == valid_draft()["title"]
    assert lesson.body_md == valid_draft()["body_md"]
    cards = _cards(db_session, lesson)
    assert len(cards) == 4
    assert {card.state for card in cards} == {CardState.new}
    active = db_session.scalars(select(Lesson.id).where(Lesson.status == LessonStatus.active))
    assert lesson.id not in set(active)
    assert fake.roles == ["score", "draft"]


def test_fr13_below_6_is_skipped(db_session: Session) -> None:
    item = add_item(db_session, origin=IngestOrigin.source)
    fake = provider(score(5, "marketing post", "news"))

    run(db_session, fake)

    db_session.refresh(item)
    assert item.status == IngestStatus.skipped
    assert (item.relevance, item.reason) == (5, "marketing post")
    assert _lessons(db_session) == []
    assert fake.roles == ["score"]


def test_fr13_6_is_kept(db_session: Session) -> None:
    item = add_item(db_session, origin=IngestOrigin.source)
    fake = provider(score(6), valid_draft())

    run(db_session, fake)

    db_session.refresh(item)
    assert item.status == IngestStatus.drafted
    assert len(_lessons(db_session)) == 1


def test_fr13_hand_sent_items_skip_the_threshold(db_session: Session) -> None:
    item = add_item(db_session, origin=IngestOrigin.webhook)
    fake = provider(score(2, "off-plan", "news"), valid_draft())

    run(db_session, fake)

    db_session.refresh(item)
    assert item.status == IngestStatus.drafted
    assert (item.relevance, item.reason) == (2, "off-plan")
    assert len(_lessons(db_session)) == 1
    assert fake.roles == ["score", "draft"]


def test_fr13_hand_sent_items_still_need_a_valid_draft(db_session: Session) -> None:
    item = add_item(db_session, origin=IngestOrigin.webhook)
    fake = provider(score(2, "off-plan", "news"), valid_draft(cards=2), valid_draft(cards=2))

    run(db_session, fake)

    db_session.refresh(item)
    assert item.status == IngestStatus.failed
    assert item.reason is not None
    assert item.reason.startswith("draft invalid:")
    assert _lessons(db_session) == []


def test_fr13_same_text_under_another_url_is_a_duplicate(db_session: Session) -> None:
    first = add_item(
        db_session, "https://example.com/a", created_at=datetime(2026, 12, 1, 10, tzinfo=UTC)
    )
    second = add_item(
        db_session, "https://mirror.example/a", created_at=datetime(2026, 12, 1, 11, tzinfo=UTC)
    )
    text = words(300)
    fetch = FakeFetch(
        {
            "https://example.com/a": page(article_html(text)),
            "https://mirror.example/a": page(article_html("  " + text.upper().replace(" ", "\n"))),
        }
    )
    fake = provider(score(), valid_draft())

    run(db_session, fake, fetch)

    db_session.refresh(first)
    db_session.refresh(second)
    assert first.status == IngestStatus.drafted
    assert second.status == IngestStatus.skipped
    assert second.reason is not None
    assert second.reason.startswith(f"duplicate of {first.id}")
    assert len(_lessons(db_session)) == 1
    assert fake.roles == ["score", "draft"]


def test_fr13_already_a_lesson(db_session: Session) -> None:
    topic = add_topic(db_session, "phase-1")
    db_session.add(
        Lesson(
            topic_id=topic.id,
            type=LessonType.link,
            title="Messages API",
            source_url="https://docs.anthropic.com/en/api/messages",
            status=LessonStatus.active,
        )
    )
    db_session.commit()
    item = add_item(db_session, "https://docs.anthropic.com/en/api/messages/")
    fetch = FakeFetch()
    fake = provider()

    run(db_session, fake, fetch)

    db_session.refresh(item)
    assert item.status == IngestStatus.skipped
    assert item.reason == "already a lesson"
    assert fetch.calls == []
    assert fake.calls == []


def test_fr13_news_topic_is_created_on_first_use(db_session: Session) -> None:
    first = add_item(db_session, "https://example.com/1")
    second = add_item(db_session, "https://example.com/2")
    fetch = FakeFetch(
        {
            "https://example.com/1": page(article_html(words(300, "first"))),
            "https://example.com/2": page(article_html(words(300, "second"))),
        }
    )
    fake = provider(
        score(8, "x", "news"), valid_draft(), score(7, "y", "news"), valid_draft(title="Two")
    )

    run(db_session, fake, fetch)

    news = list(db_session.scalars(select(Topic).where(Topic.slug == "news")))
    assert len(news) == 1
    assert (news[0].kind, news[0].name) == (TopicKind.tag, "News")
    for item in (first, second):
        db_session.refresh(item)
        assert item.status == IngestStatus.drafted
        lesson = db_session.get(Lesson, item.lesson_id)
        assert lesson is not None
        assert lesson.topic_id == news[0].id
    positions = sorted(db_session.scalars(select(Lesson.position)))
    assert positions == [0, 1]


def test_fr13_too_little_text_fails_without_a_model_call(db_session: Session) -> None:
    item = add_item(db_session)
    fetch = FakeFetch(default=page(article_html("a" * 150)))
    fake = provider()

    run(db_session, fake, fetch)

    db_session.refresh(item)
    assert item.status == IngestStatus.failed
    assert item.reason == "too little text"
    assert item.text_chars == 150
    assert fake.calls == []


def test_fr13_items_are_taken_oldest_first(db_session: Session) -> None:
    newer = add_item(db_session, "https://example.com/newer", origin=IngestOrigin.source)
    older = add_item(
        db_session,
        "https://example.com/older",
        origin=IngestOrigin.source,
        created_at=newer.created_at.replace(hour=1),
    )
    fake = provider(score(1, "older"), score(1, "newer"))
    fetch = FakeFetch(
        {
            "https://example.com/newer": page(article_html(words(300, "newer"))),
            "https://example.com/older": page(article_html(words(300, "older"))),
        }
    )

    run(db_session, fake, fetch)

    assert fetch.calls == ["https://example.com/older", "https://example.com/newer"]
    db_session.refresh(older)
    assert older.reason == "older"
    assert db_session.scalar(select(func.count()).select_from(IngestItem)) == 2
