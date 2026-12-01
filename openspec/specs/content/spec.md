# Content

## Requirements

### Requirement: FR-03 Lessons of four types grouped by topic
The backend SHALL store lessons of type `text` (Markdown body), `image` (image URL), `youtube` (YouTube URL with optional clip start and end in seconds) and `link` (web URL), each belonging to exactly one topic, and SHALL expose create, list, read, update and delete for topics and lessons over the authenticated HTTP API. A new lesson SHALL start in status `inbox` unless the request sets `status` to `active`; any other requested status MUST be rejected with 422. It MUST reject a lesson whose fields do not fit its type with status 422, and it MUST NOT delete a topic or lesson that other rows still reference. `GET /lessons` SHALL return lessons ordered by `position`, then `created_at`, then `id`; `position` is returned but MUST NOT be writable through the API. A lesson created through the API SHALL get `position` = the highest `position` among its topic's lessons + 1, or 0 when the topic has none; moving a lesson to another topic does not change its `position`.

#### Scenario: Create a topic
- **WHEN** `POST /topics` is sent with `{"slug": "phase-1", "name": "Phase 1: Foundations", "kind": "phase"}`
- **THEN** the response is 201 with a JSON body whose `id` is a UUID and whose `slug`, `name` and `kind` equal the request, and `GET /topics/{id}` returns 200 with the same body

#### Scenario: Duplicate topic slug
- **WHEN** a topic with slug `mcp` exists and `POST /topics` is sent again with slug `mcp`
- **THEN** the response is 409 and `GET /topics` lists exactly one topic with slug `mcp`

#### Scenario: Invalid topic slug or kind
- **WHEN** `POST /topics` is sent with slug `Phase 1` or with kind `chapter`
- **THEN** the response is 422 and no topic row is created

#### Scenario: Topics are listed in position order
- **WHEN** topics with positions 2, 0 and 1 exist and `GET /topics` is called
- **THEN** the response is 200 and the `position` values in the returned array are 0, 1, 2

#### Scenario: Update a topic
- **WHEN** `PATCH /topics/{id}` is sent with `{"name": "Phase 1: Basics", "position": 5}`
- **THEN** the response is 200 with the new `name` and `position`, and `GET /topics/{id}` returns them with the `slug` and `kind` unchanged

#### Scenario: Create a text lesson
- **WHEN** `POST /lessons` is sent with an existing `topic_id`, `"type": "text"`, a title and `"body_md": "# Tokens\nA token is…"`
- **THEN** the response is 201, the body has a UUID `id`, `"status": "inbox"` and the same `body_md`, and `GET /lessons/{id}` returns 200 with that body

#### Scenario: Create a lesson as active
- **WHEN** `POST /lessons` is sent for a valid text lesson with `"status": "active"`, or with `"status": "archived"`
- **THEN** the first returns 201 with `"status": "active"` and the lesson is listed by `GET /lessons?status=active`; the second returns 422 and no lesson row is created

#### Scenario: Text lesson without a body
- **WHEN** `POST /lessons` is sent with `"type": "text"` and no `body_md` (or an empty one)
- **THEN** the response is 422 and the error detail names `body_md`

#### Scenario: Create a YouTube clip lesson
- **WHEN** `POST /lessons` is sent with `"type": "youtube"`, `"media_url": "https://www.youtube.com/watch?v=zjkBMFhNj_g"`, `"video_start_s": 60` and `"video_end_s": 300`
- **THEN** the response is 201 and the body has `video_start_s` 60 and `video_end_s` 300

#### Scenario: YouTube lesson with a bad clip or URL
- **WHEN** `POST /lessons` is sent with `"type": "youtube"` and either `video_end_s` ≤ `video_start_s`, a negative `video_start_s`, or `media_url` `https://vimeo.com/123`
- **THEN** the response is 422 and no lesson row is created

#### Scenario: Clip times on a non-video lesson
- **WHEN** `POST /lessons` is sent with `"type": "text"`, a body and `"video_start_s": 10`
- **THEN** the response is 422 and the error detail names `video_start_s`

#### Scenario: Image and link lessons need their URL
- **WHEN** `POST /lessons` is sent with `"type": "image"` and no `media_url`, or with `"type": "link"` and `"source_url": "ftp://example.com/paper.pdf"`
- **THEN** the response is 422; the same requests with `https://` URLs return 201

#### Scenario: Unknown topic or lesson type
- **WHEN** `POST /lessons` is sent with a `topic_id` that does not exist, or with `"type": "podcast"`
- **THEN** the response is 422 and no lesson row is created

#### Scenario: Update a lesson's status
- **WHEN** `PATCH /lessons/{id}` is sent with `{"status": "active"}` for a lesson in `inbox`
- **THEN** the response is 200 with `"status": "active"`, and `GET /lessons?status=inbox` no longer includes that lesson while `GET /lessons?status=active` does

#### Scenario: Update that breaks the type rules
- **WHEN** `PATCH /lessons/{id}` on a text lesson sets `"body_md": ""`, or sets `"type": "link"`
- **THEN** the response is 422 and `GET /lessons/{id}` still returns the original `body_md` and `type`

#### Scenario: Move a lesson to another topic
- **WHEN** `PATCH /lessons/{id}` is sent with the `topic_id` of another existing topic, or with a random UUID as `topic_id`
- **THEN** the first returns 200, `GET /lessons?topic_id=<new topic>` includes the lesson and its `position` is unchanged; the second returns 422 and `GET /lessons/{id}` still shows the original `topic_id`

#### Scenario: List lessons by topic
- **WHEN** topic A has two lessons and topic B has one, and `GET /lessons?topic_id=<A>` is called
- **THEN** the response is 200 with exactly the two lessons of topic A

#### Scenario: Delete a lesson
- **WHEN** `DELETE /lessons/{id}` is sent for a lesson with no cards
- **THEN** the response is 204 and `GET /lessons/{id}` returns 404

#### Scenario: Delete blocked by references
- **WHEN** `DELETE /topics/{id}` is sent for a topic that has a lesson, or `DELETE /lessons/{id}` for a lesson that has a card
- **THEN** the response is 409 and the topic or lesson is still returned by its `GET`

#### Scenario: Unknown id
- **WHEN** `GET`, `PATCH` or `DELETE` is sent to `/topics/{id}` or `/lessons/{id}` with a random UUID
- **THEN** the response is 404

#### Scenario: Lessons are listed by position
- **WHEN** a topic holds lessons with positions 2, 0 and 1 (positions set through a database session), and `GET /lessons?topic_id=<topic>` is called
- **THEN** the response is 200 and the `position` values in the returned array are 0, 1, 2

#### Scenario: API-created lesson goes last in its topic
- **WHEN** a topic holds lessons with positions 1, 2 and 3 and `POST /lessons` creates a text lesson in it, and `POST /lessons` creates a text lesson in a topic with no lessons
- **THEN** the first returns 201 with `"position": 4` and is the last item of `GET /lessons?topic_id=<topic>`; the second returns 201 with `"position": 0`

#### Scenario: Lesson position is read-only through the API
- **WHEN** `POST /lessons` or `PATCH /lessons/{id}` is sent with `"position": 3`
- **THEN** the response is 422 and, for the PATCH, `GET /lessons/{id}` returns the original `position`

### Requirement: FR-04 Recall and multiple-choice cards with FSRS state
The backend SHALL store cards that belong to one lesson and SHALL expose create, list, read, update and delete for them over the authenticated HTTP API. The API MUST accept card types `recall` (prompt and answer) and `multiple_choice` (prompt, 2–6 distinct options, answer equal to one option) and MUST reject every other type with 422. The schema SHALL already hold the later types `explain_back`, `code` and `image_occlusion`. Each card SHALL carry FSRS state — `stability`, `difficulty`, `due`, `state`, `step`, `reps`, `lapses`, `last_review` — which the API returns but MUST NOT let clients write; `step` (the learning or relearning step) MUST be set exactly when `state` is `learning` or `relearning` and null otherwise. The schema SHALL hold a `reviews` table with one row per answer (card, rating 1–4, review time, duration, answer).

#### Scenario: Create a recall card
- **WHEN** `POST /cards` is sent with an existing `lesson_id`, `"type": "recall"`, `"prompt": "What does RAG stand for?"` and `"answer": "Retrieval-augmented generation"`
- **THEN** the response is 201 and the body has a UUID `id`, `"options": null`, `"state": "new"`, `"step": null`, `"reps": 0`, `"lapses": 0`, `"stability": null`, `"difficulty": null`, `"last_review": null` and a `due` within 60 seconds of the request time

#### Scenario: Create a multiple-choice card
- **WHEN** `POST /cards` is sent with `"type": "multiple_choice"`, `"options": ["stdio", "HTTP+SSE", "gRPC"]` and `"answer": "stdio"`
- **THEN** the response is 201 and the body's `options` equals the three strings in order

#### Scenario: Invalid multiple-choice card
- **WHEN** `POST /cards` is sent with `"type": "multiple_choice"` and either one option, seven options, duplicate options, or an `answer` that is not one of the options
- **THEN** the response is 422 and no card row is created

#### Scenario: Recall card shape errors
- **WHEN** `POST /cards` is sent with `"type": "recall"` and an empty `answer`, an empty `prompt`, or a non-null `options`
- **THEN** the response is 422 and the error detail names the offending field

#### Scenario: Later card types are not accepted yet
- **WHEN** `POST /cards` is sent with `"type": "explain_back"`, `"code"` or `"image_occlusion"`
- **THEN** the response is 422 and no card row is created

#### Scenario: Schema holds the later card types
- **WHEN** a card row with type `explain_back`, `code` or `image_occlusion` is inserted directly through a database session
- **THEN** the insert commits and the row reads back with that type, while an insert with type `podcast` raises a database error

#### Scenario: FSRS fields are read-only
- **WHEN** `POST /cards` or `PATCH /cards/{id}` is sent with any of `stability`, `difficulty`, `due`, `state`, `step`, `reps`, `lapses` or `last_review` in the body
- **THEN** the response is 422 and `GET /cards/{id}` (for the PATCH) shows the FSRS fields unchanged

#### Scenario: Card for an unknown lesson
- **WHEN** `POST /cards` is sent with a `lesson_id` that does not exist
- **THEN** the response is 422 and no card row is created

#### Scenario: Update a card
- **WHEN** `PATCH /cards/{id}` on a recall card is sent with `{"answer": "RAG = retrieval-augmented generation", "explanation": "See lesson 3"}`
- **THEN** the response is 200 and `GET /cards/{id}` returns the new `answer` and `explanation` with the same `type` and `prompt`

#### Scenario: Card type is immutable
- **WHEN** `PATCH /cards/{id}` on a recall card is sent with `{"type": "multiple_choice"}`
- **THEN** the response is 422 and `GET /cards/{id}` still returns `"type": "recall"`

#### Scenario: List cards of a lesson
- **WHEN** lesson A has three cards and lesson B has one, and `GET /cards?lesson_id=<A>` is called
- **THEN** the response is 200 with exactly the three cards of lesson A

#### Scenario: Delete a card
- **WHEN** `DELETE /cards/{id}` is sent for a card with no reviews
- **THEN** the response is 204 and `GET /cards/{id}` returns 404; for a card that has a review row the response is 409 and the card remains

#### Scenario: Review rating is bounded
- **WHEN** a `reviews` row is inserted through a database session with rating 0 or 5, or with a negative `duration_ms`
- **THEN** the commit raises an integrity error; the same row with rating 3 and `duration_ms` 4200 commits and reads back with those values

#### Scenario: Unknown card id
- **WHEN** `GET`, `PATCH` or `DELETE` is sent to `/cards/{id}` with a random UUID
- **THEN** the response is 404

#### Scenario: Step matches the state
- **WHEN** a card row is inserted through a database session with `state` `learning` and `step` null, with `state` `review` and `step` 0, or with `state` `learning` and `step` -1
- **THEN** each commit raises an integrity error; the same row with `state` `learning` and `step` 1, or `state` `review` and `step` null, commits

### Requirement: FR-17 Seed content: Phase 1 of the AI Engineer Learning Plan, active without review
The repository SHALL hold Phase 1 of the AI Engineer Learning Plan ("LLM fundamentals and API engineering") as seed files under `backend/seed/phase1/`: 12–15 `text` lessons and 70–90 cards of types `recall` and `multiple_choice`, every card belonging to one lesson, and the backend Docker image SHALL contain `seed/phase1`. A stdlib-only validator (`python3 -m learn_backend.seeding check <dir>`) SHALL apply the API's lesson and card rules plus the seed rules in `design.md`, report every error as `<path>:<line>: <message>`, and exit 0 when the set is valid, 1 on content errors and 2 on usage errors. An import command (`python -m learn_backend.seeding import <dir> [--dry-run]`) SHALL validate first and write nothing if validation fails; it SHALL then create or update topics, lessons and cards in one transaction, matching topics by slug and lessons and cards by stable seed keys, creating new lessons with status `active`. Re-importing MUST NOT create duplicate rows and MUST NOT change a card's FSRS state, any `reviews` row, or the status of an existing lesson. `--dry-run` MUST leave the database unchanged.

#### Scenario: The Phase 1 seed is valid and within its volume
- **WHEN** `python3 -m learn_backend.seeding check seed/phase1` is run in `backend/` with only the standard library available
- **THEN** it exits 0, and the loaded set has one topic of kind `phase`, 12–15 lessons all of type `text` with an `https://` `source_url` and a `## Key points` section, 70–90 cards, every lesson 3–8 cards, and a `multiple_choice` share between 10 % and 35 %

#### Scenario: Volatile facts are dated
- **WHEN** the Phase 1 content test scans every lesson body (each prose paragraph and each whole fenced code block), card prompt, answer, option and explanation in `seed/phase1`
- **THEN** it passes only if every paragraph, code block or card containing a price (`$` followed by a digit, `per 1M tokens` or `per million tokens`, `/MTok`) or a model-version name, matched case-insensitively with a space or hyphen as separator (`claude …<digit>`, `sonnet|opus|haiku|fable|mythos <digit>`, `gpt <digit>`, `gemini <digit>`, `llama<digit>`, `mistral …<digit>`, a standalone `o<digit>`, `embedding-<digit>`), also contains `as of late 2026`; a fixture paragraph `GPT-4o costs $2.50 per 1M tokens.` makes it fail and the same paragraph ending `(as of late 2026)` makes it pass

#### Scenario: A malformed card fails with its file and line
- **WHEN** the validator runs on a fixture folder `<dir>` whose `02-context.md` has an `### mcq` card header on line 31 with no `[x]` option, and a recall card whose `A:` line, on line 40, is empty
- **THEN** it exits 1 and prints a line starting `<dir>/02-context.md:31:` (the `### mcq` header line) naming the card key and the answer, and a line starting `<dir>/02-context.md:40:` naming the answer, and prints nothing else for the valid lessons

#### Scenario: The API's rules apply to seed files
- **WHEN** the validator runs on fixture folders that contain, respectively, a lesson with an empty body, a lesson title one character longer than `content_rules.MAX_TITLE`, an `mcq` card with seven options, and a lesson key that does not match its file name
- **THEN** each run exits 1 with a `path:line:` message naming `body_md`, `title`, `options` or `key`; and `content_rules.lesson_errors` for the empty body and `content_rules.card_errors` for the seven options each return a non-empty error list

#### Scenario: Seed rules stricter than the API
- **WHEN** the validator runs on fixture lessons with a recall answer of 61 characters, two cards with the same key, a lesson with two cards, a body link to `http://example.com`, and a lesson with no `source` line
- **THEN** it exits 1 with one `path:line:` error for each, and the same lessons fixed (answer of 60 characters, distinct keys, three cards, `https://` link, an `https://` source) make it exit 0

#### Scenario: GitHub annotation output
- **WHEN** the validator runs with `--format github` on the fixture with the missing `[x]` option
- **THEN** it exits 1 and prints `::error file=<dir>/02-context.md,line=31::` followed by the message

#### Scenario: Usage errors
- **WHEN** `check` or `import` is given a directory that does not exist, or an existing directory without `seed.json`
- **THEN** for a missing directory both exit 2 with a message naming the path; for a missing manifest both exit 1 with a line starting `<dir>/seed.json:0:`

#### Scenario: Import creates active lessons in seed order
- **WHEN** `import_seed` runs on an empty database with a valid fixture set of 1 topic, 3 lessons (files `01-`, `02-`, `03-`) and 10 cards
- **THEN** the session holds exactly 1 topic, 3 lessons all with status `active` and positions 1, 2, 3, and 10 cards each linked to the lesson of the file it was written in, with `state` `new`, `reps` 0 and a non-null `seed_key`; the report counts 1, 3 and 10 created

#### Scenario: A hand-made topic is adopted
- **WHEN** a topic with slug `phase-1`, name `Phase 1` and position 9 was created through the API, and the fixture set (topic `phase-1`, name `Phase 1: LLM fundamentals and API engineering`, position 1) is imported
- **THEN** exactly one topic with slug `phase-1` exists, with the same `id`, the manifest's name and position 1, and the imported lessons belong to it

#### Scenario: Imported lessons are listed active and in order by the API
- **WHEN** the fixture set is imported through `import_seed` on the test's connection and flushed, then `GET /lessons?status=active&topic_id=<topic>` is called
- **THEN** the response is 200 with the three lessons in file order, each with `"status": "active"` and its `position`, and no `seed_key` field appears in the body

#### Scenario: Re-import creates no duplicates and changes nothing
- **WHEN** the same valid set is imported, every topic, lesson and card row's `updated_at` is then set to `2020-01-01T00:00:00Z`, and the set is imported again
- **THEN** the row counts of `topics`, `lessons` and `cards` after the second run equal those after the first, the second report counts 0 created and 0 updated, and every row's `updated_at` is still `2020-01-01T00:00:00Z`

#### Scenario: Re-import applies edits and keeps progress
- **WHEN** a set is imported, a card is given `stability` 5.0, `reps` 2, `state` `review` and one `reviews` row, its lesson is set to `archived`, and the set is re-imported with that card's `A:` line and that lesson's title changed
- **THEN** the card has the new answer with `stability` 5.0, `reps` 2, `state` `review` and its `reviews` row unchanged; the lesson has the new title and is still `archived`; the report counts 1 lesson and 1 card updated and no rows created

#### Scenario: Rows removed from the files are reported, not deleted
- **WHEN** a set is imported and then re-imported with one card block removed from its lesson file
- **THEN** that card row still exists, the report lists its seed key as not in seed, and the command exits 0

#### Scenario: A type change aborts the whole import
- **WHEN** a set is imported and then re-imported with one lesson's title edited and one existing card changed from `recall` to `mcq`
- **THEN** the `import` command exits 1 with a message naming the card's seed key and `type`, and after it returns the lesson's title and the card's type in the database are the original ones

#### Scenario: Validation failure writes nothing
- **WHEN** `import` is run on a folder that fails validation
- **THEN** it exits 1, prints the same `path:line:` errors as `check`, and the `topics`, `lessons` and `cards` row counts are unchanged

#### Scenario: Dry run writes nothing
- **WHEN** `import --dry-run` is run on a valid set against an empty database
- **THEN** it exits 0, its output starts with `dry run: nothing written` and shows 1 topic, 3 lessons and 10 cards to create, and the `topics`, `lessons` and `cards` tables are still empty afterwards

#### Scenario: Missing database configuration
- **WHEN** `main(["import", <valid fixture>], env={}, connect=<spy>)` is called (no `DATABASE_URL`)
- **THEN** it returns 2, its output names `DATABASE_URL`, and the `connect` spy was never called

#### Scenario: The image carries the seed
- **WHEN** the `Backend tests` CI job builds the `learn-backend` image
- **THEN** `docker run --rm learn-backend test -f /app/seed/phase1/seed.json` exits 0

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
