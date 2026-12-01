"""FR-13 (modified by FR-20): a short page falls back to the entry's feed summary."""

from sqlalchemy.orm import Session

from learn_backend.models import IngestOrigin, IngestStatus
from learn_backend.pipeline.process import content_hash
from pipelinehelpers import FakeFetch, add_item, article_html, page, provider, run, score

URL = "https://www.youtube.com/watch?v=abc123"
SUMMARY = ("We build an MCP server step by step and test it with a client. " * 7).strip()


def test_fr20_feed_summary_as_fallback_text(db_session: Session) -> None:
    assert len(SUMMARY) >= 400
    short = "x" * 50
    item = add_item(
        db_session,
        URL,
        origin=IngestOrigin.source,
        title="Building an MCP server",
        feed_summary=SUMMARY,
    )
    fake = provider(score(3, "a video"))
    fetch = FakeFetch({URL: page(f"<html><body><p>{short}</p></body></html>".encode(), URL)})

    run(db_session, fake, fetch)

    [call] = fake.calls
    blocks = {block.name: block.text for block in call.data_blocks}
    assert blocks["article_text"] == SUMMARY
    assert blocks["page_title"] == "Building an MCP server"  # the page has no title
    assert short not in call.rendered
    db_session.refresh(item)
    assert (item.status, item.relevance) == (IngestStatus.skipped, 3)
    assert item.text_chars == len(SUMMARY)
    assert item.content_hash == content_hash(SUMMARY)


def test_fr20_the_page_title_wins_over_the_feed_title(db_session: Session) -> None:
    add_item(
        db_session,
        URL,
        origin=IngestOrigin.source,
        title="Feed title",
        feed_summary=SUMMARY,
    )
    fake = provider(score(3, "a video"))
    fetch = FakeFetch({URL: page(article_html("tiny", title="Page title"), URL)})

    run(db_session, fake, fetch)

    blocks = {block.name: block.text for block in fake.calls[0].data_blocks}
    assert blocks["page_title"] == "Page title"
    assert blocks["article_text"] == SUMMARY


def test_fr20_a_short_summary_does_not_save_a_short_page(db_session: Session) -> None:
    item = add_item(
        db_session, URL, origin=IngestOrigin.source, feed_summary="Too short to stand in."
    )
    fake = provider()
    fetch = FakeFetch({URL: page(b"<html><body><p>tiny</p></body></html>", URL)})

    run(db_session, fake, fetch)

    db_session.refresh(item)
    assert (item.status, item.reason) == (IngestStatus.failed, "too little text")
    assert fake.calls == []
