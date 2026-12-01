## MODIFIED Requirements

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
