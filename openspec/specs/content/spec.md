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
The backend SHALL store cards that belong to one lesson and SHALL expose create, list, read, update and delete for them over the authenticated HTTP API. The API MUST accept card types `recall` (prompt and answer), `multiple_choice` (prompt, 2–6 distinct options, answer equal to one option) and `explain_back` (prompt and answer, no options: the answer holds the key points a spoken or typed explanation must cover, FR-15, FR-24) and MUST reject every other type with 422. The schema SHALL already hold the later types `code` and `image_occlusion`. Each card SHALL carry FSRS state — `stability`, `difficulty`, `due`, `state`, `step`, `reps`, `lapses`, `last_review` — which the API returns but MUST NOT let clients write; `step` (the learning or relearning step) MUST be set exactly when `state` is `learning` or `relearning` and null otherwise. The schema SHALL hold a `reviews` table with one row per answer (card, rating 1–4, review time, duration, answer).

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

#### Scenario: Create an explain-back card
- **WHEN** `POST /cards` is sent with an existing `lesson_id`, `"type": "explain_back"`, `"prompt": "Explain why a Lithuanian paragraph costs more tokens than its English translation."` and `"answer": "Tokenizers are trained mostly on English; less common languages split into more, shorter tokens; price is per token."`
- **THEN** the response is 201 with `"type": "explain_back"`, `"options": null` and `"state": "new"`, and `GET /cards?lesson_id=<lesson>` lists it

#### Scenario: Explain-back card shape errors
- **WHEN** `POST /cards` is sent with `"type": "explain_back"` and an empty `answer`, a blank `prompt`, or `"options": ["a", "b"]`
- **THEN** the response is 422, the error detail names `answer`, `prompt` or `options` respectively, and no card row is created

#### Scenario: Later card types are not accepted yet
- **WHEN** `POST /cards` is sent with `"type": "code"` or `"image_occlusion"`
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
The repository SHALL hold Phase 1 of the AI Engineer Learning Plan ("LLM fundamentals and API engineering") as seed files under `backend/seed/phase1/`: 12–15 `text` lessons with 70–90 cards of types `recall` and `multiple_choice` plus exactly one `explain_back` card per lesson (a seed lesson may hold at most one `explain_back` card, and it does not count toward the 3–8 cards a lesson needs), every card belonging to one lesson, and the backend Docker image SHALL contain `seed/phase1`. An explain-back card is written `### explain <key>` with a `Q:` line (the prompt), an `A:` line (the key points, at most 400 characters in seed files) and an optional `Why:` line, and no option lines. A stdlib-only validator (`python3 -m learn_backend.seeding check <dir>`) SHALL apply the API's lesson and card rules plus the seed rules in `design.md`, report every error as `<path>:<line>: <message>`, and exit 0 when the set is valid, 1 on content errors and 2 on usage errors. An import command (`python -m learn_backend.seeding import <dir> [--dry-run]`) SHALL validate first and write nothing if validation fails; it SHALL then create or update topics, lessons and cards in one transaction, matching topics by slug and lessons and cards by stable seed keys, creating new lessons with status `active`. Re-importing MUST NOT create duplicate rows and MUST NOT change a card's FSRS state, any `reviews` row, or the status of an existing lesson. `--dry-run` MUST leave the database unchanged.

#### Scenario: The Phase 1 seed is valid and within its volume
- **WHEN** `python3 -m learn_backend.seeding check seed/phase1` is run in `backend/` with only the standard library available
- **THEN** it exits 0, and the loaded set has one topic of kind `phase`, 12–15 lessons all of type `text` with an `https://` `source_url` and a `## Key points` section, 70–90 cards of types `recall` and `multiple_choice`, exactly one `explain_back` card in every lesson, every lesson 3–8 `recall` and `multiple_choice` cards, and a `multiple_choice` share of the `recall` and `multiple_choice` cards between 10 % and 35 %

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

#### Scenario: Explain cards in seed files
- **WHEN** the validator runs on fixture lessons with an `### explain` card whose `A:` line is 401 characters, one whose `A:` line is empty, one with a `- [x] option` line, and a lesson with two `### explain` cards; and a lesson with 8 recall and multiple-choice cards plus one explain card; and `import_seed` runs on a valid fixture set whose lesson holds `### explain why-tokens` with a 400-character `A:` line
- **THEN** each invalid fixture exits 1 with one `path:line:` error naming `answer`, `answer`, `options` and `explain` (on the second explain card's header line) respectively; the 8 + 1 lesson exits 0; the import creates a card of type `explain_back` with that prompt and answer, `options` null, state `new` and a seed key ending `/why-tokens`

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

### Requirement: FR-16 YouTube lessons play in the app; done at 80 % watched
The app SHALL play a `youtube` lesson's clip inside the app with the YouTube IFrame Player API in the Android system WebView, on a local page loaded with base URL `https://lt.ekdev.learnunlock/` (the app ID, so the player receives it as the HTTP Referer; `origin` and `widget_referrer` set to the same value), from the `https://www.youtube-nocookie.com` host, with `start` = `video_start_s` (0 when null), `end` = `video_end_s` when set, `playsinline` 1, `autoplay` 0 and `fs` 0. The page SHALL be generated only from a video id matching `^[A-Za-z0-9_-]{11}$`, taken from an `https` `media_url` of the forms the backend accepts (FR-03: `youtube.com`, `www.youtube.com` or `m.youtube.com` `/watch` with exactly one `v`, or `youtu.be/<id>`, no port, no user info), and integer clip bounds; any other value MUST NOT produce a page and the lesson SHALL be shown as unavailable. No element SHALL be drawn over any part of the player; the player SHALL keep 16:9 at the largest size that fits the content width and the available height minus the progress line and the button below it (`playerHeightPx(widthPx, maxHeightPx)`), and SHALL be shown only when that height is at least 200 px (else unavailable until it fits again); playback SHALL pause when the app leaves the foreground.

**Lock-down.** The player's view MUST NOT get file or content access, geolocation, mixed content, multiple windows, automatic window opening or permission grants; third-party cookies SHALL be refused for it; a crashed renderer SHALL be handled (`onRenderProcessGone` returns true) so the app survives; and code in `learnApp` MUST NOT add a JavaScript interface or enable web-contents debugging. The `Learn app APK` CI job SHALL fail on the player lock-down check (`scripts/check_player_lockdown.py`, `design.md` §7); what the text check cannot see is covered by code review (security-reviewer).

The app SHALL read progress by evaluating `window.luSample()` in the page about once per second while the lesson is on screen, and SHALL accept a sample only when it decodes as a JSON string holding an object with numeric `t` and `d` in 0–86 400 seconds, an integer `s` in −2..5, `e` absent, null or an integer, and `u` (the player's `getVideoUrl()`) absent, null or a string; other results SHALL be ignored. The sample's video id is the 11-character `v` parameter of `u`; a sample whose video id is present and differs from the lesson's SHALL be ignored and the player paused. A duration `d` of 0 means unknown; a known duration MUST NOT be replaced by 0. A sample's error code SHALL make the video unavailable (2 bad request, 5 player error, 100 not found, 101 and 150 embedding blocked, any other code player error), as SHALL no ready sample (state −1 or higher) within 30 s of the page load (`playerTimedOut(loadedAtMs, nowMs, readySeen)`), a failed page load, or a crashed renderer (which MUST NOT crash the app). A main-frame navigation away from the page SHALL be opened outside the app when it is an `http`/`https` URL with a host and without whitespace, control or bidirectional control characters, and blocked otherwise.

**Watched time** is the total length of the distinct positions inside the clip window covered by steps between two consecutive samples that are both playing (state 1) and 1–3000 ms apart; the clip window is `video_start_s` (or 0) to `video_end_s` capped at the duration when it is known, to `video_end_s` while the duration is unknown, or to the duration when `video_end_s` is null; with no end and no known duration there is no window yet, and a window whose end is not after its start makes the video unavailable. The clip is **watched** when watched time × 5 ≥ window length × 4. Watched positions SHALL be stored in the local store's meta table under `video_watch:<lesson id>` when the clip first becomes watched, when the lesson is closed or marked read, and when the session screen is left, and SHALL be restored when the lesson is shown again.

In today's session (FR-18), marking a `youtube` new lesson read SHALL be refused until its clip is watched or the video is unavailable; an unavailable video SHALL show its reason and a single button that marks the lesson read without watching ("Continue without watching"), which satisfies FR-18's lesson read; no button SHALL send Edgar to YouTube, which the daily gate blocks. A `youtube` lesson opened behind a card SHALL play the same way and can be closed at any time. The player's look and platform behaviour — the Referer accepted by YouTube, nothing over the player, its size in portrait and landscape, pausing in the background, the timeout firing, the renderer crash and links opening outside the app — are checked by hand on the CI APK; the scenarios cover the logic behind them.

The scenarios use #6's `SessionController` test set-up (in-memory store, test clock, zone `Europe/Vilnius`) with the **video store**: #6's standard store where lesson L is a `youtube` lesson with `media_url` `https://www.youtube.com/watch?v=zjkBMFhNj_g`, `video_start_s` 60 and `video_end_s` 300, and "a sample at t" means the action `VideoSample` with the raw value `"{\"t\":t,\"d\":600,\"s\":1,\"e\":null,\"u\":\"https://www.youtube.com/watch?v=zjkBMFhNj_g\"}"` (a JSON string, as `evaluateJavascript` returns it).

#### Scenario: Video ids are taken only from accepted YouTube URLs
- **WHEN** `youTubeVideoId` is given `https://www.youtube.com/watch?v=zjkBMFhNj_g`, `https://youtu.be/zjkBMFhNj_g`, `https://m.youtube.com/watch?v=zjkBMFhNj_g&t=30`, `http://www.youtube.com/watch?v=zjkBMFhNj_g`, `https://vimeo.com/123`, `https://www.youtube.com/watch?v=short`, `https://www.youtube.com/watch?v=aaaaaaaaaaa&v=zjkBMFhNj_g`, `https://evil.example/watch?v=zjkBMFhNj_g` and `https://youtu.be:8443/zjkBMFhNj_g`
- **THEN** the first three return `zjkBMFhNj_g` and the other six return null

#### Scenario: The player page carries the app ID and the clip
- **WHEN** `youTubePlayerHtml` is given the clip of lesson L, the same clip without an end, and a clip whose video id is `abc'+alert(1)` or whose start is −5
- **THEN** the first page contains `videoId:'zjkBMFhNj_g'`, `start:60`, `end:300,`, `autoplay:0`, `fs:0`, `playsinline:1`, `host:'https://www.youtube-nocookie.com'`, `origin:'https://lt.ekdev.learnunlock'` and exactly one `<script src="https://www.youtube.com/iframe_api">`; the second contains `start:60` and no `end:`; the last two return null; and `PLAYER_BASE_URL` is `https://lt.ekdev.learnunlock/`

#### Scenario: Player samples are parsed strictly
- **WHEN** `parsePlayerSample` is given `"{\"t\":61.25,\"d\":300,\"s\":1,\"e\":null}"`, `"{\"t\":10,\"d\":300,\"s\":2,\"e\":150}"`, `null`, the bare object `{"t":1,"d":2,"s":1}` (not inside a string), `"{\"t\":-1,\"d\":300,\"s\":1}"`, `"{\"t\":90000,\"d\":300,\"s\":1}"`, `"{\"t\":1,\"d\":300,\"s\":7}"`, `"{\"t\":\"1\",\"d\":300,\"s\":1}"`, `"not json"` and `"{\"t\":5,\"d\":300,\"s\":1,\"e\":null,\"u\":\"https://www.youtube.com/watch?v=aaaaaaaaaaa\"}"`
- **THEN** the first returns t 61 250 ms, duration 300 000 ms, state 1, no error and no video id; the second returns state 2 with error 150, which `playerErrorReason` maps to embedding blocked; the last returns video id `aaaaaaaaaaa`, and against lesson L's clip (`zjkBMFhNj_g`) `sampleFits` judges it foreign (ignore and pause) while a sample whose `u` holds `zjkBMFhNj_g`, or that has no `u`, fits; every other input returns null

#### Scenario: 80 % of the clip, counted once per position
- **WHEN** `WatchProgress` folds, for the clip 60–300 s and duration 600 s, playing samples at every whole second from 60 to 251; then one more at 252; and separately (a) playing samples 60, 61, 62, then 250, 251, 252 (a seek); (b) 60 to 120 twice (seek back to 60 in between); (c) 60 and 61 playing, 62 paused, 63 and 64 playing; (d) 290 to 310 playing
- **THEN** after 251 the watched time is 191 000 ms and the clip is not watched; after 252 it is 192 000 ms and watched; (a) gives 4 000 ms, (b) 60 000 ms, (c) 2 000 ms and (d) 10 000 ms

#### Scenario: The clip window follows the video
- **WHEN** a clip has no end and the samples report duration 0, then duration 100 s with playing samples every second from 0 to 80, then one more sample reporting duration 0; a clip 60–300 s gets a sample reporting duration 0; and a clip 60–300 s gets a sample reporting duration 50 s
- **THEN** with duration 0 there is no window and the clip is not watched; with duration 100 s the window is 0–100 s and the clip is watched after the sample at 80, and the later duration-0 sample leaves the duration at 100 s; the 60–300 clip with duration 0 has the window 60–300 s and is not unavailable; the 60–300 clip with duration 50 s becomes unavailable with reason bad clip

#### Scenario: The player fits the screen and gives up after 30 s
- **WHEN** `playerHeightPx` is given (width 1080, max height 2000), (2400, 1000), (355, 2000) and (1080, 150); and `playerTimedOut` is given (loaded 0, now 29 999 ms, no ready sample), (0, 30 000, no ready sample) and (0, 60 000, ready sample seen)
- **THEN** the heights are 607, 1000 (the player then 1777 wide: landscape is limited by height), null and null; the timeout results are false, true and false

#### Scenario: Player lock-down guard
- **WHEN** `check_player_lockdown.py` runs on the repository and on fixtures that add `addJavascriptInterface(` to any `learnApp/src` file, import `android.webkit.WebView` in another `androidMain` file, drop `allowFileAccess = false` or `onRenderProcessGone` from the player file, or have no player file
- **THEN** it exits 0 for the repository and 1 for each fixture, naming the file and the rule

#### Scenario: Navigation out of the player
- **WHEN** `playerNavigation` is given `https://www.youtube.com/watch?v=zjkBMFhNj_g`, `HTTPS://Example.org/a`, `intent://scan/#Intent;scheme=zxing;end`, `javascript:alert(1)`, `file:///sdcard/x`, `market://details?id=x` and `https://example.org/‮exe`
- **THEN** the first two are opened outside the app and the other five are blocked

#### Scenario: The video lesson is marked read only after 80 %
- **WHEN** on the video store x1, y1 and x2 are answered right, the lesson-read action is sent, samples at every whole second from 60 to 251 are sent and the lesson-read action is sent again, then a sample at 252 and the lesson-read action at 06:10:00Z
- **THEN** after the reviews the state is lesson L as the new lesson with video media; both early lesson-read actions leave the state unchanged and the stored plan's `lessonReadAtMs` null; after 252 the media shows the clip as watched; after the last action the plan has `lessonReadAtMs` for 06:10:00Z, the meta value `video_watch:<L>` decodes to the single interval 60 000–252 000 ms, and the state is card l2

#### Scenario: A video that cannot play does not block the session
- **WHEN** on the video store, with the reviews settled and lesson L shown, the sample `"{\"t\":0,\"d\":0,\"s\":-1,\"e\":150}"` is sent and then the lesson-read action; and separately the action `VideoUnavailable(TIMEOUT)` is sent and then the lesson-read action
- **THEN** in both cases the lesson's media is unavailable (embedding blocked, timeout) before the lesson-read action, and after it the plan has `lessonReadAtMs` set and the state is card l2

#### Scenario: Watched parts survive leaving the screen
- **WHEN** on the video store, with lesson L shown, samples at every whole second from 60 to 150 are sent, then `LeaveScreen`, and a new controller on the same store opens
- **THEN** the meta value `video_watch:<L>` decodes to 60 000–150 000 ms; the new controller's first state is lesson L whose media reports 90 000 ms watched; and a stored value `garbage` under that key is read as nothing watched

#### Scenario: A video behind a card can be closed at once
- **WHEN** on the video store, after the reviews are settled and lesson L is shown, samples 60 to 252 are sent and L is marked read, card l2 is answered with "gRPC" and Continue is sent, and then the lesson is closed with no sample sent
- **THEN** the state after Continue is lesson L opened from card l2 with video media, and after closing it is card l1

### Requirement: FR-23 Image lessons show their image in the app, with zoom
The app SHALL show an `image` lesson's image above its optional Markdown body, at content width, and on tap in a full-screen viewer with pinch zoom from 1× to 5×, pan, double-tap (1× → 2.5× about the tapped point; any other scale → 1×) and a close button of at least 48 dp outside the image. The image SHALL be loaded only for a lesson of type `image` with status `active` whose `media_url` passes the image URL policy: scheme `https`; a host that, after lowercasing and removing one trailing dot, has at least two labels, every label of letters, digits and hyphens not starting or ending with a hyphen, a last label containing a letter (so no IPv4 form such as `127.1`; bracketed IPv6 is refused), and is not `localhost`, `ts.net`, `local`, `internal`, `lan` or `home.arpa`, nor a name ending in one of them after a dot (a name-based check only: resolved addresses are not checked); no user info, no port other than 443, at most 2048 characters, and no whitespace, control or bidirectional control characters. Any other image lesson SHALL show the text `Strings.imageNotLoaded` and its URL as text, without loading anything.

The image SHALL be fetched with an HTTP client separate from the backend client that sends no `Authorization`, `Cookie` or `Referer` header, follows at most 3 redirects and only to URLs that pass the same policy, accepts only a 200 response with content type `image/png`, `image/jpeg`, `image/webp` or `image/gif`, and refuses a body larger than 10 MiB (by `Content-Length` before reading, or while reading). Decoding SHALL downsample by a power of two until the longer side is at most 2048 px. A failed load SHALL show a short reason (never exception text or the response body) and MUST NOT stop the lesson from being marked read; opening an image lesson and marking it read satisfies FR-18's "lesson read". The viewer's gestures, sizes and dark mode are checked by hand on the CI APK; the scenarios cover the URL policy, the fetch, the downsampling and the zoom maths. The `Learn app APK` CI job SHALL keep #6's media guard and SHALL also fail when code under `learnApp/src/commonMain/` in `ui/markdown/` or `domain/markdown/` mentions `ImageFetcher`, `LessonImageLoader`, `LessonImageView` or `decodeImage`.

#### Scenario: Image URL policy
- **WHEN** `ImagePolicy.check` is given `https://upload.wikimedia.org/a/b.png`, `HTTPS://Example.org/x.png`, `https://example.org:443/x.png`, `http://example.org/x.png`, `https://192.168.1.10/x.png`, `https://[::1]/x.png`, `https://localhost/x.png`, `https://minipc.tail1234.ts.net/x.png`, `https://printer.local/x.png`, `https://user@example.org/x.png`, `https://example.org:8443/x.png`, `https://example/x.png`, a 2049-character https URL, `https://example.org/‮x.png` and `https://example.org/a b.png`, `https://minipc.tail1234.ts.net./x.png` and `https://127.1/x.png`
- **THEN** the first three return true and the other fourteen return false

#### Scenario: Only active image lessons load
- **WHEN** `ImagePolicy.mayLoad` is given an `active` image lesson with `media_url` `https://example.org/d.png`, the same lesson in status `inbox`, and an `active` `text` lesson with that `media_url`
- **THEN** it returns true, false and false

#### Scenario: The image fetch sends nothing personal and stays in bounds
- **WHEN** `ImageFetcher` fetches `https://img.example.org/d.png` from a `MockEngine` that answers (1) 200 `image/png` with 1 024 bytes; (2) 302 to `http://img.example.org/d.png`; (3) 302 to a new `https` path four times in a row; (4) 200 `image/png` with `Content-Length` 10 485 761; (5) 200 `image/png` with a 10 485 761-byte body and no length; (6) 200 `text/html`; (7) 200 `image/svg+xml`; (8) 404; (9) a network error; and separately fetches `http://img.example.org/d.png`
- **THEN** (1) is loaded with the 1 024 bytes and its request carries no `Authorization`, `Cookie` or `Referer` header; (2) fails as a blocked URL after one request; (3) fails as too many redirects after 4 requests; (4) and (5) fail as too large; (6) and (7) as not an image; (8) as an HTTP status; (9) as offline; the `http` URL fails as a blocked URL with no request made

#### Scenario: Large images are downsampled
- **WHEN** `sampleSize` is given 4000 × 3000, 2048 × 1000, 8193 × 100 and 100 000 × 10 with a limit of 2048
- **THEN** it returns 2, 1, 8 and 64

#### Scenario: Zoom stays inside the image
- **WHEN** a square image fits a 1000 × 1000 viewport and `ZoomState` gets a double tap at the centre, a double tap at (0, 0) from 1×, a second double tap, a pinch by 10× from 1×, a pinch by 0.1× from 2×, and a pan of (+2000, 0) at 2×; and an image fitting the same viewport at 1000 × 500 is zoomed to 1.5× and panned by (+1000, +1000)
- **THEN** the results are 2.5× with offset (0, 0); 2.5× with offset (750, 750); 1× with offset (0, 0); 5×; 1× with offset (0, 0); offset x 500 at 2×; and for the wide image offset (250, 0) at 1.5×

#### Scenario: An image lesson is read when opened
- **WHEN** on #6's standard store with lesson L changed to an `active` `image` lesson with `media_url` `https://example.org/d.png` and body `Caption.`, the reviews are settled and the lesson-read action is sent at once
- **THEN** the lesson state before the action has image media that may load and the body `Caption.`; after it the plan has `lessonReadAtMs` set and the state is card l2

#### Scenario: Markdown cannot reach the image loader
- **WHEN** `check_no_remote_media.py` runs on the repository and on fixture folders where `ui/markdown/MarkdownView.kt` mentions `LessonImageLoader` or `domain/markdown/Markdown.kt` mentions `decodeImage`
- **THEN** it exits 0 for the repository and 1 for each fixture, naming the file and the word

### Requirement: FR-24 Grade an explanation against its lesson
The backend SHALL grade a learner's explanation of an `explain_back` card (FR-15) against the card's lesson and reference answer, asynchronously, in a separate `grader` process; the API process MUST NOT call a model or hold the provider key (NFR-01).

**Requests.** `POST /grades` SHALL accept exactly `review_id` (a client-generated UUID: the id the answer's review will have), `card_id`, `answer_text` (1–4 000 characters, not blank, no NUL character) and `answer_mode` (`typed` or `spoken`), store a *live* grade with status `pending`, and answer 202 with the grade. `answer_text` length is counted in Unicode code points. The card MUST exist and be of type `explain_back`, otherwise the response is 422 naming `card_id`. Repeating a `review_id` with the same content SHALL answer 200 with the stored grade and store nothing; repeating it with different content SHALL answer 409 `{"detail": {"code": "id_conflict"}}` and change nothing. When 20 live grades are `pending` or `grading`, a new request SHALL be refused with 429 `{"detail": {"code": "grade_queue_full"}}` and nothing stored. `GET /grades/{review_id}` SHALL return the grade, or 404 for an unknown id, with exactly the fields `review_id`, `card_id`, `status` (`pending`, `grading`, `done` or `failed`), `score` (0–3), `suggested_rating`, `missing_points`, `feedback` and `error`; `score`, `suggested_rating`, `missing_points` and `feedback` are non-null exactly when the status is `done`, and `error` (`invalid_output`, `provider_error` or `budget`) exactly when it is `failed`. `suggested_rating` SHALL be `score + 1` (0 Again, 1 Hard, 2 Good, 3 Easy). Both routes need the bearer token (NFR-03).

**Late grading.** When `POST /reviews` stores a new review (201) of an `explain_back` card whose `answer_text` is not blank and whose `reviewed_at` is at most 7 days before the server's time, and no grade with the review's id exists, the backend SHALL add a *late* `pending` grade with the review's id, its answer text cut to its first 4 000 Unicode code points and answer mode `spoken` when the review's is `spoken`, otherwise `typed`, in the review's transaction. Late grades MUST NOT count toward the live queue limit. A grade MUST NOT change any review's rating or any card's FSRS state.

**Grading.** The grader (`python -m learn_backend.worker grade-loop`, compose service `grader`) SHALL take `pending` grades one at a time, live grades before late ones (Edgar is waiting for a live one), each oldest `created_at` first, then `review_id`; it SHALL mark the grade `grading` with the claim time and commit before calling the model, and hold no database transaction open during the call. It SHALL call `complete_json` with role `grade`, `max_tokens` 800, a system prompt holding only the grading instructions, and the data blocks `lesson_title`, `lesson_text` (the lesson's `body_md` cut to its first 24 000 characters, empty when the lesson has none), `card_prompt`, `reference_answer` (the card's answer, then a blank line and its explanation when it has one) and `learner_answer`, in that order (SEC-01); the schema is an object with exactly `score` (integer 0–3), `missing_points` (array of at most 5 strings of 1–200 characters) and `feedback` (string of 1–600 characters), all required. A valid reply SHALL make the grade `done` with its fields. A reply that fails the schema SHALL make it `failed` with error `invalid_output`, without a repair call. A retryable provider error SHALL return the grade to `pending` with `attempts` increased by 1, and the third attempt SHALL make it `failed` with error `provider_error`; a non-retryable provider error SHALL make it `failed` with `provider_error` at once. A provider authentication failure (`ProviderFatal`) SHALL return the grade to `pending` without counting an attempt and stop the grader with exit code 1. A grade left `grading` for more than 5 minutes (a grader that died) SHALL be returned to `pending` with `attempts` increased by 1, or made `failed` with `provider_error` when that is its third attempt, before the next grade is taken. Before each model call the grader SHALL check `GRADE_MAX_TOKENS_PER_DAY` (input + output tokens of the `llm_calls` rows with purpose `grade` in the 24 hours before now; default 200 000, allowed 1 000–5 000 000) and, when it is used up, make the grade `failed` with error `budget` without calling the model. Every call SHALL be recorded in `llm_calls` with purpose `grade` and no `item_id` (NFR-01). Log lines and `llm_calls` rows MUST NOT contain answer text. The grader SHALL refuse to start with an `LLM_PROVIDER` other than `claude`, as the worker does. When no grade is pending the grader SHALL wait `GRADE_POLL_SECONDS` (default 1, allowed 1–10) before looking again; an unexpected error while grading one grade (any other exception) SHALL be logged by its type only and count as a retryable provider error for that grade (back to `pending` with `attempts` increased by 1, `failed` with `provider_error` on the third), and the loop goes on.

**Storage.** Grades SHALL live in a `grades` table keyed by `review_id`, with a `source` of `live` (from `POST /grades`) or `late` (from `POST /reviews`), without a foreign key to `reviews` (a grade normally exists before its review), with `card_id` referencing `cards` `ON DELETE CASCADE`. The unused `reviews.llm_grade` column SHALL be dropped. `llm_calls.purpose` SHALL accept `grade`.

The scenarios use the API test client with the CI token, an `explain_back` card E (prompt `Explain why Lithuanian text costs more tokens.`, answer `Tokenizers favour English; Lithuanian splits into more tokens; price is per token.`, explanation `See lesson 1.`) in a text lesson L titled `Tokens` with body `B`, the server clock at 2026-12-01T10:00:00Z, and `grade_once` with a `FakeProvider` and default grader settings unless a scenario says otherwise.

#### Scenario: Request a grade
- **WHEN** `POST /grades` is sent with `{"review_id": R, "card_id": E, "answer_text": "Lithuanian splits into more tokens.", "answer_mode": "spoken"}` and then `GET /grades/R`
- **THEN** the POST answers 202 and the GET 200, both with `review_id` R, `card_id` E, `status` `pending` and `score`, `suggested_rating`, `missing_points`, `feedback` and `error` null, and exactly one `grades` row exists for R with that answer text, mode `spoken` and source `live`

#### Scenario: The grader grades the oldest pending grade
- **WHEN** grades R1 (created 10:00:00Z) and R2 (created 10:00:01Z) are pending for card E and `grade_once` runs once with a FakeProvider replying `{"score": 2, "missing_points": ["Price is per token"], "feedback": "Mostly right."}` with usage 1500/120
- **THEN** `GET /grades/R1` shows `status` `done`, `score` 2, `suggested_rating` 3, `missing_points` `["Price is per token"]`, `feedback` `Mostly right.` and `error` null; R2 is still `pending`; the FakeProvider recorded one call with role `grade` and `max_tokens` 800 whose blocks `lesson_title`, `lesson_text`, `card_prompt`, `reference_answer`, `learner_answer` hold `Tokens`, `B`, E's prompt, `Tokenizers favour English; Lithuanian splits into more tokens; price is per token.\n\nSee lesson 1.` and R1's answer text; and `llm_calls` holds one row with purpose `grade`, outcome `ok`, 1500 input and 120 output tokens and `item_id` null

#### Scenario: Score maps to a suggested rating
- **WHEN** `suggested_rating` is called with 0, 1, 2, 3, and with -1 and 4
- **THEN** it returns 1, 2, 3 and 4, and raises `ValueError` for -1 and 4

#### Scenario: Only explain cards are graded
- **WHEN** `POST /grades` is sent with a valid body whose `card_id` is a `recall` card, and with a random UUID as `card_id`
- **THEN** both responses are 422 with an error detail naming `card_id`, and no `grades` row exists

#### Scenario: Invalid grade requests
- **WHEN** `POST /grades` is sent with `answer_text` `""`, `"   "`, 4 001 code points, or containing a NUL character; with `answer_mode` `"choice"`; with a non-UUID `review_id`; or with an extra field `"score": 3`
- **THEN** each response is 422 naming the field (`answer_text`, `answer_mode`, `review_id` or `score`), and no `grades` row exists; the same body with 4 000 code points answers 202

#### Scenario: Replaying a grade request
- **WHEN** the same `POST /grades` body is sent twice, and then a body with the same `review_id` and a different `answer_text`
- **THEN** the first answers 202 and the second 200 with the same grade and one `grades` row; the third answers 409 with `{"detail": {"code": "id_conflict"}}` and the stored answer text is unchanged

#### Scenario: Unknown grade and missing token
- **WHEN** `GET /grades/<random UUID>` is sent with the token, and `POST /grades` with a valid body and `GET /grades/R` are sent without it
- **THEN** the first answers 404; the other two answer 401 and no `grades` row is created

#### Scenario: The queue is bounded
- **WHEN** 19 live grades are `pending` and 1 live grade is `grading`, and a new valid `POST /grades` is sent; then one of them is set `done` and the request is sent again; and separately 30 late grades are `pending` and no live grade, and a valid `POST /grades` is sent
- **THEN** the first answers 429 with `{"detail": {"code": "grade_queue_full"}}` and 20 `grades` rows exist; the second answers 202; the third answers 202 (late grades do not count)

#### Scenario: Live grades go first
- **WHEN** late grade L1 (created 09:00Z) and live grade V1 (created 09:05Z) are pending and `grade_once` runs once with a valid reply
- **THEN** V1 is `done`, L1 is still `pending`, and `GET /grades/V1` shows it; a second run grades L1

#### Scenario: Answer length counts code points
- **WHEN** `POST /grades` is sent with an `answer_text` of 3 999 `a` characters followed by `😀` (4 000 code points, 4 001 UTF-16 units); and `POST /reviews` stores a review of E whose answer text is 3 999 `a` characters, then `😀`, then `b`
- **THEN** the first answers 202 and stores the text unchanged; the late grade's answer text is the 3 999 `a` characters followed by `😀` (4 000 code points, the emoji intact)

#### Scenario: An unexpected error is retried
- **WHEN** a pending grade is taken and the FakeProvider's reply callable raises `RuntimeError("boom")`, and `grade_once` runs
- **THEN** `grade_once` returns without raising, the grade is `pending` with `attempts` 1, and no captured log line contains `boom`

#### Scenario: Long lessons are cut, missing bodies are empty
- **WHEN** a pending grade's card belongs to a lesson whose `body_md` is 30 000 characters, and another's to a `link` lesson with no `body_md`, and a card without explanation; and `grade_once` runs twice
- **THEN** the first call's `lesson_text` block is exactly the first 24 000 characters of the body; the second call's `lesson_text` block is empty and its `reference_answer` block is exactly the card's answer

#### Scenario: An invalid reply fails without a repair call
- **WHEN** the FakeProvider's reply lacks `feedback`, and in a second case has `score` 4
- **THEN** each grade is `failed` with `error` `invalid_output` and `score` null, the FakeProvider recorded exactly one call per grade, and each `llm_calls` row has outcome `invalid_output`

#### Scenario: Provider errors
- **WHEN** the FakeProvider raises `ProviderError(retryable=True, status=529)` for a pending grade on three successive `grade_once` runs; and for another grade raises `ProviderError(retryable=False, status=400)` once
- **THEN** the first grade is `pending` with `attempts` 1, then `pending` with 2, then `failed` with `error` `provider_error` and `attempts` 3; the second is `failed` with `provider_error` after one run

#### Scenario: A bad key stops the grader
- **WHEN** the FakeProvider raises `ProviderFatal` for a pending grade, and `worker.main(["grade-loop"], env, deps)` runs with fakes whose grade run raises `ProviderFatal`
- **THEN** `grade_once` raises `ProviderFatal` and the grade is `pending` with `attempts` 0; `main` returns 1

#### Scenario: Daily grading budget
- **WHEN** `GRADE_MAX_TOKENS_PER_DAY` is 5 000 and `llm_calls` holds `grade` rows totalling 5 200 tokens created 2 hours ago, and one grade is pending; and in a second case the `grade` rows 2 hours old total 4 000, `draft` rows 2 hours old total 9 000 and `grade` rows 25 hours old total 3 000
- **THEN** in the first case the FakeProvider records no call and the grade is `failed` with `error` `budget`; in the second the FakeProvider records the call and the grade is `done`

#### Scenario: A grade abandoned mid-call is retried
- **WHEN** grade G1 is `grading` claimed 6 minutes ago with `attempts` 0, G2 is `grading` claimed 6 minutes ago with `attempts` 2, G3 is `grading` claimed 2 minutes ago, and `grade_once` runs with a valid reply
- **THEN** G1 is `done` with `attempts` 1, G2 is `failed` with `provider_error` and `attempts` 3, G3 is still `grading` and the FakeProvider recorded exactly one call (for G1)

#### Scenario: No transaction during the model call
- **WHEN** `grade_once` runs with a FakeProvider reply callable that records `session.in_transaction()` and reads the grade's status through a second connection
- **THEN** it recorded `False` and the status `grading`

#### Scenario: Answer text stays out of logs and call rows
- **WHEN** a pending grade's answer text contains `ANSWER-MARKER-7f3a`, and `grade_once` runs once with a valid reply and once (for a second such grade) with an invalid reply, capturing log output
- **THEN** no captured log line and no `llm_calls` column value contains `ANSWER-MARKER-7f3a`

#### Scenario: Answers recorded offline are graded later
- **WHEN** `POST /reviews` (201) stores a review with id R of card E with `answer_mode` `spoken`, `answer_text` `Lithuanian needs more tokens.` and `reviewed_at` one hour before the server's time
- **THEN** a `pending` grade R with source `late` exists for card E with that answer text and mode `spoken`

#### Scenario: Reviews that get no late grade
- **WHEN** `POST /reviews` stores, each with a valid body: a review of E whose id already has a grade with another text; a review of a `recall` card with answer text; a review of E with `answer_text` `"   "`; a review of E with no answer text; and a review of E with `reviewed_at` 8 days before the server's time
- **THEN** each answers 201, the existing grade keeps its text, and no other `grades` row exists

#### Scenario: A grade never changes the schedule
- **WHEN** grade R for card E (state `new`) is `done` with score 0, and `POST /reviews` is sent with id R, card E, `rating` 3 and `reviewed_at` 2026-12-01T09:59:00Z
- **THEN** the response is 201 with `review.rating` 3 and a `card` equal to `review_card` of E's earlier state with rating 3 at that time, and grade R is unchanged

#### Scenario: The grader loop
- **WHEN** `grade_loop(run, sleep, poll_s=1, iterations=4)` is called with a `run` returning `graded`, `idle`, raising `RuntimeError`, then `idle`; and with a `run` raising `ProviderFatal` on its first call
- **THEN** `run` was called 4 times and `sleep` 3 times, each with 1 (after `idle`, the error and `idle`, never after `graded`), and the loop returns; the second loop raises `ProviderFatal` after one call and `sleep` was never called

#### Scenario: Grader settings
- **WHEN** `load_grader_settings` is called with every required variable set and `GRADE_POLL_SECONDS` and `GRADE_MAX_TOKENS_PER_DAY` unset; with `GRADE_POLL_SECONDS` `0`, `11` or `one`; with `GRADE_MAX_TOKENS_PER_DAY` `999` or `5000001`; and with `LLM_PROVIDER` `openai`
- **THEN** the first returns a poll interval of 1 second and a daily cap of 200 000, and each other call raises `ConfigError` whose message names the variable

#### Scenario: The grades schema
- **WHEN** the migrated database is inspected, and rows are inserted through a database session: a grade with `score` 4; a grade with status `done` and no score; a grade with status `failed` and no error; a grade with status `pending` and score 2; a grade with source `other`; an `llm_calls` row with purpose `grade` and one with purpose `other`
- **THEN** table `grades` exists and `reviews` has no column `llm_grade`; the five grade inserts and the `other` purpose each raise an integrity error, and the `grade` purpose commits

#### Scenario: Deleting a card deletes its grades
- **WHEN** card E has a grade and no review, and `DELETE /cards/E` is sent
- **THEN** the response is 204 and no `grades` row references E

### Requirement: FR-12 Share a URL to the app → draft lesson in the inbox
The Android app SHALL accept `ACTION_SEND` shares of type `text/plain` in an activity without its own screen, take the first valid `http`/`https` URL from the shared text (`EXTRA_TEXT`) and send it to the backend's `POST /ingest` (FR-14) with the bearer token of the stored settings, so the news pipeline fetches, scores and drafts it into the inbox (FR-13; hand-sent items skip the relevance threshold). A URL is taken from the first `http://` or `https://` (case-insensitive) that starts the text or follows a character that is not a letter or digit, up to the first whitespace, control character, `<`, `>` or `"`, after trimming trailing `. , ; : ! ? ' *` and trailing `)` or `]` that have no matching opening bracket in the URL; it is valid when it has a non-empty host, no user info, at most 2048 characters and no invisible format character (Unicode category Cf, which includes the bidirectional controls, zero-width characters, U+FEFF and the soft hyphen), else the scan continues. The share's `EXTRA_SUBJECT` SHALL be sent as `note` after control characters and invisible format characters (Cf) become spaces, whitespace runs collapse and the text is trimmed and cut to 500 characters, and omitted when blank or equal to the URL. A share without a valid URL SHALL store and send nothing. At most 30 shares SHALL be accepted into the outbox per local day (device time zone; counted in meta `share_day_count:<yyyy-mm-dd>`); a further share of a URL not already waiting SHALL store and send nothing and report the daily limit, while a URL already waiting is not counted again.

Shares SHALL wait in an outbox in the local store (meta key `share_outbox`), in share order, at most 50, an identical URL string kept once. The outbox SHALL be sent in order when a share arrives, when the app starts and after every successful sync (FR-19's sync status reporting a last-sync time different from the one seen when following started): a 201 or 200 response removes the item, as does any other 2xx or a 2xx whose body the app cannot read (treated as already known); a 409, 422 or other 4xx except 401, 408 and 429 removes it and counts it as refused; a 401, 408, 429, 5xx, unreadable response or network error stops the sending and keeps that item and every later one; without stored settings nothing is sent. Sends MUST NOT run concurrently. The request body SHALL hold only `url` and, when present, `note`. After each share the app SHALL show a short message saying whether the link was sent, was already known to the backend, was saved for later (offline, no settings, or token not accepted), was refused, found no link, hit the daily limit, or did not fit the outbox (reported only when the outbox is still full after a send attempt, and never for a URL already waiting); the share activity SHALL close as soon as it has read the shared text and the message SHALL be shown by the application when the send attempt ends; the home screen's sync card SHALL show the number of links waiting and refused when not zero. The token and exception text MUST NOT appear in any message, in the stored outbox or refused count, or in any result's text form. These Android pieces (the share sheet entry, the activity closing at once, the message arriving afterwards, the sync-card lines on screen, the sends at start and after a sync in the running app) are checked by hand on the CI APK; the scenarios cover the logic behind them.

The scenarios use `ShareOutbox` on #5's in-memory `LocalStore`, a fake `CredentialStore` holding URL `http://minipc.tail1234.ts.net:8000` and token T, a test clock and `LearnApi` over a Ktor `MockEngine`.

#### Scenario: The first web link is taken from shared text
- **WHEN** `extractSharedUrl` is given `Read this: https://example.org/a.`, `(see https://en.wikipedia.org/wiki/Foo_(bar))`, `ftp://x.org/f https://a.example/c`, `https://user:pw@x.org/ then https://ok.example/`, `no link here`, `Title\nhttps://youtu.be/zjkBMFhNj_g?si=abc`, `HTTPS://Example.org/A`, `xhttps://evil.example`, `https://`, `https://example.org/‮exe`, an https URL of 2049 characters, `https://exa\u200Bmple.org/` (a zero-width space), and 100 000 repetitions of `https:`
- **THEN** it returns `https://example.org/a`, `https://en.wikipedia.org/wiki/Foo_(bar)`, `https://a.example/c`, `https://ok.example/`, null, `https://youtu.be/zjkBMFhNj_g?si=abc`, `HTTPS://Example.org/A`, null, null, null, null, null and null, the last within 2 seconds on the CI JVM

#### Scenario: The subject becomes a clean note
- **WHEN** `shareNote` is given the subjects `  Some   title\n`, `a\u0000b`, `a\u200Bb\u202Ec`, 600 `a` characters, `   `, and the URL itself, each with URL `https://example.org/a`
- **THEN** it returns `Some title`, `a b`, `a b c`, 500 `a` characters, null and null

#### Scenario: A share is sent to the ingest webhook
- **WHEN** `submit("MCP update https://www.anthropic.com/news/mcp", "MCP spec change")` is called and the engine answers `POST /ingest` with 201 `{"created": true, "item": {…}}`
- **THEN** the engine received exactly one request, `POST http://minipc.tail1234.ts.net:8000/ingest` with `Authorization: Bearer T` and the JSON body `{"url":"https://www.anthropic.com/news/mcp","note":"MCP spec change"}` (no other field); the result is `Sent`; the outbox is empty

#### Scenario: A link the backend already has
- **WHEN** `submit("https://example.org/a", null)` is answered with 200 `{"created": false, "item": {…}}`
- **THEN** the request body is `{"url":"https://example.org/a"}`, the result is `AlreadyQueued` and the outbox is empty

#### Scenario: Offline shares wait and go out after the next sync
- **WHEN** `submit` is called for `https://a.example/1` and then `https://a.example/2` while the engine throws a network error, then `followSyncs` starts on a `MutableStateFlow<SyncStatus>` whose `lastSyncAt` is null, and that flow is then set to a status with `lastSyncAt` 2026-12-01T07:00:00Z while the engine answers 201
- **THEN** both submits return `Saved(OFFLINE)`, each made one request, and the outbox held both in share order; starting `followSyncs` sends nothing; after the new `lastSyncAt` the engine received `/1` then `/2` and the outbox is empty

#### Scenario: Refused links are dropped and counted, transient errors keep the order
- **WHEN** the outbox holds `/1`, `/2`, `/3` and a flush gets 422 for `/1`, 503 for `/2`; then a second flush gets 201 for `/2` and 401 for `/3`
- **THEN** the first flush sends `/1` and `/2` only and leaves `/2`, `/3` with the refused count 1; the second sends `/2` and `/3` and leaves only `/3`, and the result says the token was not accepted

#### Scenario: Nothing to send without settings or a link
- **WHEN** the credential store holds nothing and `submit("https://example.org/a", null)` is called; and with credentials, `submit("just text", "Title")` is called
- **THEN** the first returns `Saved(NOT_CONFIGURED)` with no request made and one item waiting; the second returns `NoLink`, makes no request and leaves the outbox as it was

#### Scenario: The outbox is bounded and deduplicated
- **WHEN** while offline 50 different URLs are shared (over two local days, so the daily limit does not apply), then on a third day a 51st, then the first one again; then the engine answers 201 and a 52nd URL is shared
- **THEN** the 51st makes one send attempt (for the first waiting item), returns `Full` and is not stored; sharing the first URL again returns `Saved(OFFLINE)`, not `Full`, and leaves 50 items with that URL once; the 52nd share's send attempt empties the outbox and it returns `Sent`

#### Scenario: One send at a time
- **WHEN** one item waits and two `flush()` calls start concurrently against an engine that suspends before answering 201
- **THEN** the engine receives exactly one `POST /ingest` for that URL

#### Scenario: A damaged outbox is not fatal
- **WHEN** the meta value `share_outbox` is `garbage` and `submit("https://example.org/a", null)` is called while offline
- **THEN** the result is `Saved(OFFLINE)` and the stored outbox decodes to exactly that one item

#### Scenario: The token stays out of stored and shown text
- **WHEN** the outbox holds `/1` and `/2`, a flush gets 500 for `/1` with a body containing T; then a flush gets 422 with a body containing T for `/1` and a network error for `/2`; and `submit` returns its result
- **THEN** the stored `share_outbox` and `share_rejected` meta values, every `ShareResult.toString()` and `FlushResult.toString()`, and the message string do not contain T

#### Scenario: Share messages and status lines
- **WHEN** `shareToast` is given each `ShareResult`, and `shareStatusLines` is given (2 waiting, 1 refused) and (0, 0)
- **THEN** each result maps to its own `Strings` constant (`shareSent`, `shareAlreadyQueued`, `shareSavedOffline`, `shareSavedNoSettings`, `shareSavedUnauthorized`, `shareRejected`, `shareNoLink`, `shareQueueFull`, `shareDailyLimit`), none containing T; the first lines are `Strings.sharePending` with 2 and `Strings.shareRejectedCount` with 1, the second is empty

#### Scenario: At most 30 shares a day
- **WHEN** while offline, with the device zone Europe/Vilnius, 30 different URLs are shared on 2026-12-01; then a 31st; then the first URL again; then the 31st again at 2026-12-01T22:30:00Z (00:30 on 2026-12-02 local)
- **THEN** the first 30 return `Saved(OFFLINE)` and meta `share_day_count:2026-12-01` is `30`; the 31st returns `DailyLimit`, makes no request and is not stored; the first URL again returns `Saved(OFFLINE)` and the count stays `30`; on the new day the 31st returns `Saved(OFFLINE)`, `share_day_count:2026-12-02` is `1` and the previous day's key is gone

#### Scenario: A 2xx the app cannot read does not block the outbox
- **WHEN** `submit("https://example.org/a", null)` is answered with 201 and the body `not json`
- **THEN** the result is `AlreadyQueued` and the outbox is empty
