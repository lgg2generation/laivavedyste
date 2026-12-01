# Content

## Requirements

### Requirement: FR-03 Lessons of four types grouped by topic
The backend SHALL store lessons of type `text` (Markdown body), `image` (image URL), `youtube` (YouTube URL with optional clip start and end in seconds) and `link` (web URL), each belonging to exactly one topic, and SHALL expose create, list, read, update and delete for topics and lessons over the authenticated HTTP API. A new lesson SHALL start in status `inbox` unless the request sets `status` to `active`; any other requested status MUST be rejected with 422. It MUST reject a lesson whose fields do not fit its type with status 422, and it MUST NOT delete a topic or lesson that other rows still reference.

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
- **THEN** the first returns 200 and `GET /lessons?topic_id=<new topic>` includes the lesson; the second returns 422 and `GET /lessons/{id}` still shows the original `topic_id`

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

### Requirement: FR-04 Recall and multiple-choice cards with FSRS state
The backend SHALL store cards that belong to one lesson and SHALL expose create, list, read, update and delete for them over the authenticated HTTP API. The API MUST accept card types `recall` (prompt and answer) and `multiple_choice` (prompt, 2–6 distinct options, answer equal to one option) and MUST reject every other type with 422. The schema SHALL already hold the later types `explain_back`, `code` and `image_occlusion`. Each card SHALL carry FSRS state — `stability`, `difficulty`, `due`, `state`, `reps`, `lapses`, `last_review` — which the API returns but MUST NOT let clients write. The schema SHALL hold a `reviews` table with one row per answer (card, rating 1–4, review time, duration, answer).

#### Scenario: Create a recall card
- **WHEN** `POST /cards` is sent with an existing `lesson_id`, `"type": "recall"`, `"prompt": "What does RAG stand for?"` and `"answer": "Retrieval-augmented generation"`
- **THEN** the response is 201 and the body has a UUID `id`, `"options": null`, `"state": "new"`, `"reps": 0`, `"lapses": 0`, `"stability": null`, `"difficulty": null`, `"last_review": null` and a `due` within 60 seconds of the request time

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
- **WHEN** `POST /cards` or `PATCH /cards/{id}` is sent with any of `stability`, `difficulty`, `due`, `state`, `reps`, `lapses` or `last_review` in the body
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
