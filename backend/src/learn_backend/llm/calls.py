"""The call log: one `llm_calls` row and one log line per model call (NFR-01).

Rows and log lines hold purpose, provider, model, tokens, outcome and duration:
never prompt text, never the key.
"""

import logging
import uuid
from datetime import datetime

from sqlalchemy.orm import Session

from learn_backend.llm import Usage
from learn_backend.models import LlmCall

log = logging.getLogger("learn_backend.llm")
MAX_ERROR = 500


def record_call(
    session: Session,
    *,
    item_id: uuid.UUID | None,
    purpose: str,
    provider: str,
    model: str,
    usage: Usage,
    outcome: str,
    duration_ms: int,
    created_at: datetime,
    error: str | None = None,
) -> LlmCall:
    """Add the row and commit at once, so tokens are recorded whatever happens next."""
    row = LlmCall(
        item_id=item_id,
        purpose=purpose,
        provider=provider,
        model=model,
        input_tokens=usage.input_tokens,
        output_tokens=usage.output_tokens,
        outcome=outcome,
        error=error[:MAX_ERROR] if error else None,
        duration_ms=max(0, duration_ms),
        created_at=created_at,
    )
    session.add(row)
    session.commit()
    log.info(
        "llm_call purpose=%s model=%s in=%d out=%d outcome=%s ms=%d",
        purpose,
        model,
        usage.input_tokens,
        usage.output_tokens,
        outcome,
        row.duration_ms,
    )
    return row
