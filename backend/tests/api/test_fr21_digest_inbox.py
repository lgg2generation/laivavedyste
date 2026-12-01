"""FR-21: the weekly digest shows up in the inbox like any other lesson, without ingest data."""

from datetime import UTC, datetime

from fastapi.testclient import TestClient
from sqlalchemy.orm import Session

from learn_backend.models import IngestOrigin, IngestStatus
from pipelinehelpers import FakeFetch, add_item, provider, run


def test_fr21_get_inbox_lists_the_digest(client: TestClient, db_session: Session) -> None:
    add_item(
        db_session,
        "https://example.com/skipped",
        origin=IngestOrigin.source,
        title="A [skipped] post",
        status=IngestStatus.skipped,
        relevance=5,
        reason="marketing post",
        processed_at=datetime(2026, 12, 3, 9, 0, tzinfo=UTC),
    )
    fake = provider()

    run(db_session, fake, FakeFetch(), now=datetime(2026, 12, 7, 6, 0, tzinfo=UTC))

    response = client.get("/inbox")
    assert response.status_code == 200, response.text
    [entry] = [e for e in response.json() if e["lesson"]["title"] == "Skipped in 2026-W49"]
    assert entry["ingest"] is None
    assert entry["cards"] == []
    assert entry["lesson"]["status"] == "inbox"
    assert (
        r"- [A \[skipped\] post](https://example.com/skipped) — 5/10: marketing post"
        in entry["lesson"]["body_md"]
    )
    assert "digest_week" not in entry["lesson"]
    assert fake.calls == []
