## ADDED Requirements

### Requirement: FR-10 Reviews work offline and sync when the backend is reachable
The app SHALL keep a local copy of topics, lessons, cards with their FSRS state, and review rows, and SHALL let a review be recorded without any connection to the backend. Recording a review SHALL store it with a client-generated UUID, the device time (whole milliseconds) and the answer fields, SHALL schedule the card on the device with `Fsrs.reviewCard`, a Kotlin port of FR-02's scheduler that MUST reproduce every case of `backend/tests/fixtures/fsrs_cases.json`, and SHALL queue the review for upload. A review whose time is earlier than the card's last review SHALL be kept as history without changing the card, as on the backend.

When the backend is reachable, a sync SHALL first send the queued reviews to `POST /reviews` one at a time in the order they were recorded. A 201 or 200 response SHALL remove the review from the queue and set the local card to the card state the backend returned (the server wins), after which the card's still-queued reviews SHALL be re-applied on top in recorded order. A 409, 422 or other 4xx response except 401, 408 and 429 SHALL move the review to a rejected list from which it is never sent again. A 401, 408, 429 or 5xx response, a timeout or a network error SHALL stop the sync and keep that review and every later one queued in the same order. Only after the queue is sent SHALL a full sync pull `GET /topics`, `GET /lessons`, `GET /cards`, `GET /reviews?since=` (paged) and `GET /session/today?tz=<device zone>`, and SHALL replace the local content with the result in one transaction only if every request succeeded; local topics, lessons and cards missing from the pull SHALL be removed. Syncs MUST NOT run concurrently. The app SHALL sync on start, after a recorded review (sending the queue only), on "Sync now" and after saving settings.

The backend SHALL serve `GET /reviews?since=<datetime with UTC offset>&limit=<1–1000, default 1000>`, returning review rows (including `created_at`, `applied`, `too_fast`) with `created_at` at or after `since` (all rows without `since`), ordered by `created_at` then `id`, at most `limit`, behind the bearer token; a `since` without offset or a `limit` outside 1–1000 MUST be rejected with 422.

The backend URL and the device token SHALL be entered in a settings screen. The URL MUST use `https`, or `http` only for a host ending in `.ts.net`; the token MUST be 20–512 characters of `A–Z a–z 0–9 _ -`. The token SHALL be stored encrypted by the platform and MUST NOT appear in logs, in sync status text or in any error the app stores. The home screen SHALL show the sync status: last successful sync, number of queued and rejected reviews, the last error, and today's review count computed on the phone and reported by the server.

#### Scenario: App matches the shared FSRS fixture
- **WHEN** `FsrsFixtureTest` parses the generated `FSRS_CASES_JSON` (built by Gradle from `backend/tests/fixtures/fsrs_cases.json`) and feeds every case to `Fsrs.reviewCard`
- **THEN** state, step, due, last review, reps and lapses equal the expected values exactly and stability and difficulty within 1e-9, `fsrs_version` is `6.3.4`, the parameters, retention, steps and maximum interval equal `Fsrs`'s constants, and every coverage kind (`new`, `learning`, `review`, `relearning` × `rating-1`…`rating-4`, `short-term`, `long-term`, `early`, `overdue-100d`, `max-interval`) has a case; otherwise the test fails naming the case or kind

#### Scenario: Kotlin port rejects a bad rating
- **WHEN** `Fsrs.reviewCard` is called with rating 0 or 5
- **THEN** it throws `IllegalArgumentException`

#### Scenario: Offline review is scheduled and queued
- **WHEN** the in-memory store holds a new card C and `recordReview(C, rating = 3, reviewedAt = 2026-12-01T06:00:00.123456Z, durationMs = 4200)` is called with no HTTP client involved
- **THEN** card C has state `learning`, step 1, stability 2.3065, `reps` 1 and due 2026-12-01T06:10:00.123Z; `queued()` returns one review with a version-4 UUID, card C, rating 3, `reviewedAt` 2026-12-01T06:00:00.123Z and `tooFast` false

#### Scenario: Older offline review is history only
- **WHEN** card C's `last_review` is 2026-12-01T06:00:00Z and a review of C at 2026-11-30T06:00:00Z is recorded
- **THEN** the review is queued with `applied` false and card C's FSRS fields are unchanged

#### Scenario: Queue is sent in recorded order
- **WHEN** reviews R1 (card A), R2 (card B) and R3 (card A) are recorded in that order and `sync()` runs against a `MockEngine` that answers each `POST /reviews` with 201
- **THEN** the engine receives three `POST <base>/reviews` requests in the order R1, R2, R3, each with header `Authorization: Bearer <stored token>` and a JSON body whose `id`, `card_id`, `rating`, `reviewed_at`, `duration_ms` equal the recorded values, and `queued()` is empty afterwards

#### Scenario: Server card state wins
- **WHEN** review R of card A is queued and `POST /reviews` answers 201 with a `card` whose stability is 9.99 and due is 2026-12-05T06:00:00Z, different from the locally computed state
- **THEN** after the sync the local card A has stability 9.99 and due 2026-12-05T06:00:00Z

#### Scenario: Still-queued reviews are replayed over the server state
- **WHEN** reviews R1 and R2 of card A are queued, `POST /reviews` answers R1 with 201 and card state S, and R2's request fails with a network error
- **THEN** the sync result is `Offline`, R2 is still queued, and local card A equals `Fsrs.reviewCard(S, R2.rating, R2.reviewedAt)`

#### Scenario: A replay answered with 200 drains the queue
- **WHEN** a queued review is answered with 200 (the backend already had it)
- **THEN** it leaves the queue and the local card takes the returned state, as for 201

#### Scenario: Rejected reviews are not retried
- **WHEN** reviews R1, R2, R3 are queued and the backend answers R1 with 409 `{"detail": {"code": "id_conflict"}}`, R2 with 422, R3 with 201, and then `sync()` runs a second time
- **THEN** the first sync sends all three; the second sends no `POST /reviews`; the status shows 0 queued and 2 rejected, and R1's stored reason contains `409`

#### Scenario: Transient failures keep the queue in order
- **WHEN** reviews R1 and R2 are queued and the first `POST /reviews` gets a 500, a 429, a 408 or a network error, and a later sync gets 201 for both
- **THEN** the failing sync sends only R1, makes no pull request and leaves R1 and R2 queued; the later sync sends R1 then R2 with bodies identical to the first attempt

#### Scenario: Rejected token stops the sync
- **WHEN** `POST /reviews` (or, with an empty queue, `GET /topics`) answers 401
- **THEN** the sync result is `Unauthorized`, no further request is made, the queue is unchanged, and the status lines say the token was not accepted

#### Scenario: Pull replaces local content
- **WHEN** the store holds topic T, lesson L and cards A and X, and a full sync pulls T (renamed), L, card A with new FSRS state and a new card B, two reviews, and a session response with `"max_reviews": 5`
- **THEN** the store has T with the new name, cards A (with the pulled state) and B but not X, both reviews as synced, and `sessionMaxReviews()` returns 5

#### Scenario: Pull is all or nothing
- **WHEN** a full sync gets 200 for `GET /topics` and `GET /lessons` but 500 for `GET /cards`
- **THEN** the store's topics, lessons, cards, reviews and stored cursor are exactly as before the sync and the result is `ServerError`

#### Scenario: Reviews are pulled with a cursor
- **WHEN** the first full sync gets review pages from `GET /reviews` (the first with `limit` rows, the second with fewer), and a second full sync follows
- **THEN** the first sync's first request has no `since`, its second request has `since` equal to the last row's `created_at`; the second sync's request has `since` 5 minutes before the newest `created_at` received; a row received twice is stored once

#### Scenario: Stuck review cursor
- **WHEN** `GET /reviews` returns a full page of `limit` rows whose last `created_at` equals the `since` that was sent
- **THEN** the sync stops with error kind `cursor_stuck` and the store is unchanged

#### Scenario: Session request carries the device time zone
- **WHEN** a full sync runs with the injected zone `Europe/Vilnius`
- **THEN** the engine receives `GET <base>/session/today?tz=Europe%2FVilnius` (or the unescaped `/`) and the server's `reviews_due_total` appears in the status

#### Scenario: Unknown response fields are ignored
- **WHEN** `GET /cards` returns cards with an extra field `"future_field": 1`
- **THEN** the pull succeeds and the cards are stored

#### Scenario: One sync at a time
- **WHEN** two `sync()` calls are started concurrently with one queued review and a `MockEngine` that suspends before answering
- **THEN** the engine receives exactly one `POST /reviews` for that review id

#### Scenario: Sync without settings
- **WHEN** no credentials are stored and `sync()` runs
- **THEN** no request is made, the result is `NotConfigured`, and the status lines tell Edgar to open Settings

#### Scenario: Backend URL and token validation
- **WHEN** `BackendSettings.validate` is given `https://learn.example.org`, `http://minipc.tail1234.ts.net:8000/` and a 43-character `token_urlsafe` token; and separately `http://100.101.102.103:8000`, `http://example.org`, `ftp://minipc.tail1234.ts.net`, `https://user@host.ts.net`, `https://host.ts.net/api?x=1`, an empty URL, a 19-character token and a token containing a space
- **THEN** the first set is valid (the second URL normalised to `http://minipc.tail1234.ts.net:8000`); each value of the second set produces an error on its field

#### Scenario: Token never appears in text
- **WHEN** credentials with token `T` (a fixed 43-character test token) are stored, and syncs end with 401, with a network error and with a 500 whose body contains `T`
- **THEN** `Credentials.toString()`, every `SyncResult.toString()`, the stored last error and every line from `syncStatusLines` do not contain `T`

#### Scenario: Status lines
- **WHEN** `syncStatusLines` is given a status with last sync 2026-12-01T07:30:00Z in zone `Europe/Vilnius`, 3 queued, 1 rejected, last error `offline`, 12 reviews computed on the phone and 12 reported by the server
- **THEN** the lines contain `09:30`, the queued count 3 next to `Strings.syncQueued`, the rejected count 1 next to `Strings.syncRejected`, `Strings.syncErrorOffline`, and both counts 12; with 0 rejected the rejected line is absent

#### Scenario: Backend lists reviews since a time
- **WHEN** reviews were created through `POST /reviews` at three different times and `GET /reviews` is called without `since`, with `since` equal to the second row's `created_at`, and with `limit=1`
- **THEN** the responses are 200 with all three rows ordered by `created_at` then `id`, the last two rows, and only the first row respectively; each row has `id`, `card_id`, `rating`, `reviewed_at`, `created_at`, `applied` and `too_fast`

#### Scenario: Invalid review listing
- **WHEN** `GET /reviews` is called with `since=2026-12-01T06:00:00` (no offset), `limit=0` or `limit=1001`
- **THEN** each response is 422 and the error detail names `since` or `limit`

#### Scenario: Review listing needs a token
- **WHEN** `GET /reviews` is sent without a token
- **THEN** the response is 401
