"""NFR-01: every model call is logged with its tokens and outcome, never with the key.

Uses the real ClaudeProvider over an `httpx.MockTransport`, so the key is
actually sent in a header and the test can check it reaches no row and no log line.
"""

import itertools
import json
import logging
from typing import Any

import httpx
import pytest
from sqlalchemy import select
from sqlalchemy.orm import Session

from learn_backend.llm.claude import ClaudeProvider
from learn_backend.models import IngestStatus, LlmCall
from pipelinehelpers import FakeFetch, add_item, run_once_with, score, valid_draft

# Built at runtime and not shaped like a real key (SEC-02).
KEY = "-".join(["call", "log", "test", "key", "value"])


def tool_reply(tool_input: dict[str, Any], usage: tuple[int, int]) -> httpx.Response:
    return httpx.Response(
        200,
        json={
            "content": [{"type": "tool_use", "id": "t", "name": "emit", "input": tool_input}],
            "usage": {"input_tokens": usage[0], "output_tokens": usage[1]},
        },
    )


def test_nfr01_every_call_is_logged(db_session: Session, caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level(logging.DEBUG)
    item = add_item(db_session)
    replies = iter(
        [
            tool_reply(score(8), (600, 40)),
            tool_reply({**valid_draft(), "status": "active"}, (900, 1500)),
            tool_reply(valid_draft(), (1000, 1200)),
        ]
    )
    sent: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        sent.append(request)
        return next(replies)

    claude = ClaudeProvider(
        api_key=KEY,
        models={"score": "score-model-x", "draft": "draft-model-y"},
        transport=httpx.MockTransport(handler),
        sleep=lambda _: None,
    )

    run_once_with(db_session, claude, FakeFetch())

    db_session.refresh(item)
    assert item.status == IngestStatus.drafted
    assert all(request.headers["x-api-key"] == KEY for request in sent)
    rows = list(db_session.scalars(select(LlmCall).where(LlmCall.item_id == item.id)))
    by_purpose = {row.purpose: row for row in rows}
    assert len(rows) == 3
    expected = {
        "score": ("ok", 600, 40, "score-model-x"),
        "draft": ("invalid_output", 900, 1500, "draft-model-y"),
        "repair": ("ok", 1000, 1200, "draft-model-y"),
    }
    for purpose, (outcome, tokens_in, tokens_out, model) in expected.items():
        row = by_purpose[purpose]
        assert (row.outcome, row.input_tokens, row.output_tokens) == (
            outcome,
            tokens_in,
            tokens_out,
        )
        assert (row.provider, row.model) == ("claude", model)
        assert row.duration_ms >= 0
        assert KEY not in (row.error or "")
    assert KEY not in caplog.text
    assert any("llm_call purpose=score" in r.getMessage() for r in caplog.records)
    for request in sent:
        assert KEY not in json.dumps(json.loads(request.content))
    assert list(itertools.islice(replies, 1)) == []
