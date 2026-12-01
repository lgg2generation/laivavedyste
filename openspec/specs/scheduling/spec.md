# Scheduling

## Requirements

### Requirement: FR-02 Schedule cards with FSRS
The backend SHALL schedule each card with FSRS-6 as implemented by py-fsrs 6.3.4 — its 21 default parameters, desired retention 0.9, learning steps 1 min and 10 min, relearning step 10 min, maximum interval 36500 days, no fuzzing — from the card's state, step, stability, difficulty and last review, the rating (1 Again, 2 Hard, 3 Good, 4 Easy) and the review time. A card in state `new` SHALL be scheduled as py-fsrs's Learning state at step 0 with no stability or difficulty. Every scheduled review SHALL increase `reps` by 1, and a rating of Again on a card in state `review` SHALL increase `lapses` by 1.

`learn_backend.scheduler.review_card(card, rating, reviewed_at)` (stdlib only) SHALL compute the new state, and the JSON fixture `backend/tests/fixtures/fsrs_cases.json` SHALL hold reference cases (input card, rating, review time → expected state, step, stability, difficulty, due, last review, reps, lapses) that both this backend and the app's Kotlin port are tested against.

`POST /reviews` SHALL accept one review with a client-generated UUID `id`, `card_id`, `rating`, `reviewed_at` (with a UTC offset), `duration_ms`, optional `answer_mode` and `answer_text`; it SHALL store the review row and the card's new FSRS state in one transaction, scheduled from `reviewed_at` (not the server time), and return both. A review whose `duration_ms` is under 3000 SHALL still be scheduled and stored, with `too_fast` set to true. A repeated `id` with the same content MUST NOT schedule the card again; a repeated `id` with different content MUST be rejected with 409 and `{"detail": {"code": "id_conflict"}}` and change nothing. A review whose `reviewed_at` is earlier than the card's `last_review` (for example from a second device that was offline) SHALL be stored as history with `applied` false and MUST NOT change the card; every other stored review has `applied` true. Reviews SHALL be accepted whatever the status of the card's lesson.

#### Scenario: New card rated Good enters learning
- **WHEN** `POST /reviews` is sent for a new card with `"rating": 3` and `"reviewed_at": "2026-12-01T08:00:00+02:00"`
- **THEN** the response is 201 and `card` has `"state": "learning"`, `"step": 1`, `stability` 2.3065, `difficulty` 2.1181 (±0.0001), `"reps": 1`, `"lapses": 0`, `last_review` 2026-12-01T06:00:00Z and `due` 2026-12-01T06:10:00Z, and `GET /cards/{id}` returns the same state

#### Scenario: New card rated Hard or Again stays on the first step
- **WHEN** `review_card` is called for a new card reviewed at 2026-12-01T06:00:00Z with rating 2, and again for a new card with rating 1
- **THEN** both results have state `learning` and step 0; the Hard card is due at 06:05:30Z with stability 1.2931, the Again card at 06:01:00Z with stability 0.212 and difficulty 6.4133

#### Scenario: New card rated Easy graduates
- **WHEN** `POST /reviews` is sent for a new card with `"rating": 4` and `"reviewed_at": "2026-12-01T06:00:00Z"`
- **THEN** `card` has `"state": "review"`, `"step": null`, `stability` 8.2956, `difficulty` 1.0 and `due` 2026-12-09T06:00:00Z

#### Scenario: Again sends a review card to relearning
- **WHEN** a card in state `review` with stability 10, difficulty 5, `reps` 4, `lapses` 0 and `last_review` 2026-11-21T06:00:00Z is reviewed at 2026-12-01T06:00:00Z with rating 1
- **THEN** the card has state `relearning`, step 0, due 2026-12-01T06:10:00Z, stability 1.3920 (±0.0001), `reps` 5 and `lapses` 1

#### Scenario: Better ratings give longer intervals
- **WHEN** the same review card (stability 10, difficulty 5, last review 10 days before) is reviewed at 2026-12-01T06:00:00Z with Hard, Good and Easy through `review_card`
- **THEN** the cards are due 23, 32 and 51 days later respectively, all in state `review`, and `lapses` stays 0

#### Scenario: Relearning card graduates on Good
- **WHEN** a card in state `relearning` at step 0 is reviewed with rating 3 at least 10 minutes after its last review
- **THEN** it has state `review`, step null and a due date at least 1 day after the review time

#### Scenario: Backend matches the shared fixture
- **WHEN** `tests/unit/test_fr02_fsrs_fixture.py` feeds every case in `fsrs_cases.json` to `review_card` (locally with `python3 -m pytest tests/unit`)
- **THEN** state, step, due, last review, reps and lapses equal the expected values exactly and stability and difficulty within 1e-9, otherwise the test fails naming the case

#### Scenario: Fixture covers every path
- **WHEN** the same test inspects `fsrs_cases.json`
- **THEN** it finds cases for every input state (`new`, `learning`, `review`, `relearning`) with every rating 1–4, reviews under and over one day after the last review, a review card reviewed before its due date, one more than 100 days overdue, an interval capped at 36500 days, a learning card whose step is past the configured steps, and an interval whose unrounded value is exactly half a day (rounded half to even), otherwise the test fails naming the missing kind

#### Scenario: Fixture agrees with py-fsrs
- **WHEN** the `Backend tests` CI job runs `tests/oracle/test_fr02_fsrs_oracle.py` with `fsrs==6.3.4` installed
- **THEN** py-fsrs's `Scheduler(enable_fuzzing=False)` reproduces every fixture case (state, step, due, last review exactly; stability and difficulty within 1e-6), the fixture's parameters equal `fsrs.scheduler.DEFAULT_PARAMETERS`, and 200 seeded random review sequences give the same results from `review_card` and py-fsrs, otherwise the job fails

#### Scenario: Review time comes from the client
- **WHEN** `POST /reviews` is sent with a `reviewed_at` three days before the server's current time
- **THEN** the card's `last_review` equals that `reviewed_at` and its `due` is computed from it, and the stored review row has that `reviewed_at`

#### Scenario: Fast answers are scheduled but flagged
- **WHEN** `POST /reviews` is sent for two new cards with `"rating": 3`, one with `"duration_ms": 2999` and one with `3000`
- **THEN** both responses are 201 with `card.reps` 1; the review rows have `too_fast` true and false respectively, as do the responses' `review.too_fast`

#### Scenario: Replaying a review is harmless
- **WHEN** the same `POST /reviews` body (same `id`) is sent twice
- **THEN** the first response is 201 and the second is 200 with the same `review`, the card's `reps` is 1 and its `due` unchanged after the second request, and exactly one review row has that `id`

#### Scenario: Reusing a review id with different content
- **WHEN** a review with `id` X exists and `POST /reviews` is sent with `id` X and a different `rating`
- **THEN** the response is 409 with body `{"detail": {"code": "id_conflict"}}`, the stored review keeps its rating, and the card's FSRS state is unchanged

#### Scenario: Review older than the card's last review is kept as history
- **WHEN** a card's `last_review` is 2026-12-01T06:00:00Z and `POST /reviews` is sent for it with `"reviewed_at": "2026-11-30T06:00:00Z"` and `"rating": 1`
- **THEN** the response is 201 with `review.applied` false and `card` equal to the card before the request (same `due`, `stability`, `reps`, `lapses`, `last_review`); the review row exists with `applied` false, and `GET /cards/{id}` shows the unchanged state

#### Scenario: Replaying a history-only review
- **WHEN** the same body as in the previous scenario is sent again
- **THEN** the response is 200 with `review.applied` false, and exactly one review row has that `id`

#### Scenario: Applied reviews are marked
- **WHEN** `POST /reviews` is sent for a new card with a current `reviewed_at`
- **THEN** the response's `review.applied` is true and the review row has `applied` true

#### Scenario: Review of a card in an archived lesson
- **WHEN** a card's lesson has status `archived` (or `inbox`) and `POST /reviews` is sent for the card with `"rating": 3`
- **THEN** the response is 201 with `review.applied` true and `card.reps` 1

#### Scenario: Invalid review
- **WHEN** `POST /reviews` is sent with `rating` 0 or 5, `duration_ms` -1, `answer_mode` `"telepathy"`, a `reviewed_at` without a UTC offset, a `reviewed_at` more than 5 minutes after the server's current time, a `reviewed_at` before 2020-01-01T00:00:00Z (such as year 0001), an `answer_text` containing a NUL character, a non-UUID `id`, or an extra field such as `"stability": 3`
- **THEN** the response is 422 naming the field, and no review row is created and the card is unchanged

#### Scenario: Review for an unknown card
- **WHEN** `POST /reviews` is sent with a random UUID as `card_id`
- **THEN** the response is 422 and the error detail names `card_id`

#### Scenario: Reviews need a token
- **WHEN** `POST /reviews` is sent without a token, with a valid body
- **THEN** the response is 401 and no review row is created
