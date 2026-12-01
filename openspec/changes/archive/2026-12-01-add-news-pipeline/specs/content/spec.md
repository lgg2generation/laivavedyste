## ADDED Requirements

### Requirement: FR-11 Inbox: new content waits for approval; approve/archive
Lessons created by the news pipeline SHALL be created in status `inbox`; lessons created through `POST /lessons` keep FR-03's default. `GET /inbox` SHALL return every `inbox` lesson, newest first by `created_at`, then `id` descending, each with its cards (ordered by `created_at`, then `id`) and, when the lesson came from the news pipeline, the item's `item_id`, `url`, `relevance` and `reason` (otherwise `ingest` is null). `POST /inbox/{lesson_id}/approve` SHALL set an `inbox` lesson to `active` and its `position` to the highest `position` among the other lessons of its topic + 1, and `POST /inbox/{lesson_id}/archive` SHALL set an `inbox` lesson to `archived`; each is a single request with no body. Both MUST answer 409 and change nothing for a lesson that is not in `inbox`, and 404 for an unknown id. Inbox lessons MUST NOT appear in today's session (FR-01 already counts only `active` lessons).

#### Scenario: The inbox lists drafts with their cards and score
- **WHEN** the pipeline has drafted lesson P (relevance 8, reason `MCP spec change`, 4 cards), lesson M was created with `POST /lessons` in status `inbox`, their `created_at` values are set through a database session to 2026-12-01T10:00Z for P and 2026-12-01T11:00Z for M, an `active` lesson A exists, and `GET /inbox` is called
- **THEN** the response is 200 with exactly two entries, M first then P; P's entry has 4 `cards` and `ingest` with `relevance` 8, `reason` `MCP spec change` and the item's `url`; M's entry has `cards` `[]` and `ingest` null; A is not listed

#### Scenario: Approve moves a lesson into the deck
- **WHEN** topic T holds active lessons with positions 1, 2 and 3 and inbox lesson P whose `position` was set to 2 through a database session, and `POST /inbox/{P}/approve` is sent
- **THEN** the response is 200 with `"status": "active"` and `"position": 4`; `GET /inbox` no longer lists P and `GET /lessons?status=active&topic_id=<T>` lists it last

#### Scenario: Archive keeps a lesson out of the deck
- **WHEN** `POST /inbox/{P}/archive` is sent for inbox lesson P
- **THEN** the response is 200 with `"status": "archived"`, and P is in neither `GET /inbox` nor `GET /lessons?status=active`

#### Scenario: Only inbox lessons can be approved or archived
- **WHEN** `POST /inbox/{A}/approve` is sent for active lesson A, `POST /inbox/{R}/archive` for archived lesson R, and `POST /inbox/{random uuid}/approve`
- **THEN** the first two return 409 with `{"detail": "lesson is not in the inbox"}` and `GET /lessons/{id}` shows their `status` and `position` unchanged; the third returns 404

#### Scenario: Inbox routes need a token
- **WHEN** `GET /inbox`, `POST /inbox/{id}/approve` or `POST /inbox/{id}/archive` is sent without a token
- **THEN** every response is 401 and the lesson's `status` is unchanged
