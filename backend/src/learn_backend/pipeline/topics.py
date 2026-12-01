"""The pipeline's `news` topic (FR-13, FR-21): kind `tag`, created on first use."""

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from learn_backend.models import Topic, TopicKind
from learn_backend.pipeline import prompts


def news_topic(session: Session) -> Topic:
    """The `news` topic, added (and flushed, not committed) when missing."""
    topic = session.scalar(select(Topic).where(Topic.slug == prompts.NEWS_TOPIC))
    if topic is None:
        highest = session.scalar(select(func.coalesce(func.max(Topic.position), -1)))
        topic = Topic(
            slug=prompts.NEWS_TOPIC,
            name="News",
            kind=TopicKind.tag,
            position=int(highest) + 1,
        )
        session.add(topic)
        session.flush()
    return topic
