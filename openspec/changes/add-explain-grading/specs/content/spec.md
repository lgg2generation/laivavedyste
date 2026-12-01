## ADDED Requirements

### Requirement: FR-23 Grade an explanation against its lesson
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

## MODIFIED Requirements

### Requirement: FR-04 Recall and multiple-choice cards with FSRS state
The backend SHALL store cards that belong to one lesson and SHALL expose create, list, read, update and delete for them over the authenticated HTTP API. The API MUST accept card types `recall` (prompt and answer), `multiple_choice` (prompt, 2–6 distinct options, answer equal to one option) and `explain_back` (prompt and answer, no options: the answer holds the key points a spoken or typed explanation must cover, FR-15, FR-23) and MUST reject every other type with 422. The schema SHALL already hold the later types `code` and `image_occlusion`. Each card SHALL carry FSRS state — `stability`, `difficulty`, `due`, `state`, `step`, `reps`, `lapses`, `last_review` — which the API returns but MUST NOT let clients write; `step` (the learning or relearning step) MUST be set exactly when `state` is `learning` or `relearning` and null otherwise. The schema SHALL hold a `reviews` table with one row per answer (card, rating 1–4, review time, duration, answer).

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
