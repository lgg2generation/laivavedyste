## ADDED Requirements

### Requirement: FR-19 Sync with the backend
When the backend is reachable, the app SHALL sync its local store (FR-10) with it. A sync SHALL first send the queued reviews to `POST /reviews` one at a time in the order they were recorded. A 201 or 200 response SHALL mark the review synced and set the local card to the card state the backend returned (the server wins), with the card's still-queued reviews re-applied on top. A 409, 422 or other 4xx response except 401, 408 and 429 SHALL mark the review rejected, and it MUST NOT be sent again. A 401, 408, 429 or 5xx response, a timeout or a network error SHALL stop the sync and keep that review and every later one queued in the same order. A sync that sends the queue only (`sync(pull = false)`) MUST NOT make any GET request unless a review was rejected in that sync, which forces the full pull. Only after the queue is sent SHALL a full sync pull `GET /topics`, `GET /lessons`, `GET /cards`, `GET /reviews?since=&limit=<page size>` (paged with a cursor; page size a `SyncEngine` constructor parameter, default 1000) and `GET /session/today?tz=<device zone>`, and SHALL replace the local content, the review rows and the review limit (`max_reviews`) in one transaction only if every request succeeded; a pulled review whose `id` matches a local queued or rejected review settles it as synced (FR-10). Syncs MUST NOT run concurrently. The app SHALL sync on start, after a recorded review (sending the queue only), on "Sync now" and after saving settings; these UI triggers are checked by hand on the CI APK, the engine behaviour by the scenarios below.

The backend SHALL include `max_reviews`, the `SESSION_MAX_REVIEWS` in effect, in the `GET /session/today` response, and SHALL serve `GET /reviews?since=<datetime with UTC offset>&limit=<1–1000, default 1000>`, returning review rows with exactly the fields `id`, `card_id`, `rating`, `reviewed_at`, `duration_ms`, `answer_mode`, `answer_text`, `created_at`, `applied` and `too_fast` whose `created_at` is at or after `since` (all rows without `since`), ordered by `created_at` then `id`, at most `limit`, behind the bearer token; a `since` without offset or a `limit` outside 1–1000 MUST be rejected with 422.

The backend URL and the device token SHALL be entered in a settings screen. The URL MUST use `https`, or `http` only for a host ending in `.ts.net` (a subdomain, not `ts.net` itself); its host SHALL be lowercased and a trailing dot removed before the check and before storing, matching how Android's network security config compares hosts; the token MUST be 20–512 characters of `A–Z a–z 0–9 _ -`. Saving settings with an empty token field SHALL keep the stored token (and MUST fail validation when none is stored); saving a URL different from the stored one SHALL clear the review cursor, so the next full sync pulls every review. The token SHALL be stored by the platform credential store (encrypted with an Android Keystore key on Android); when the stored token cannot be decrypted, the store SHALL clear it and report no credentials, so the app asks for settings again. The token MUST NOT appear in logs, in sync status text or in any error the app stores. The Android app MUST allow cleartext traffic only to `ts.net` and its subdomains: `network_security_config.xml` SHALL set `cleartextTrafficPermitted="false"` in its `base-config` and list `ts.net` as the only domain with cleartext permitted, which the `Learn app APK` CI job checks. The home screen SHALL show the sync status: last successful sync, number of queued and rejected reviews, the last error, and today's review count computed on the phone and reported by the server.

#### Scenario: Queue is sent in recorded order
- **WHEN** reviews R1 (card A), R2 (card B) and R3 (card A) are recorded in that order and `sync()` runs against a `MockEngine` that answers each `POST /reviews` with 201
- **THEN** the engine receives three `POST <base>/reviews` requests in the order R1, R2, R3, each with header `Authorization: Bearer <stored token>` and a JSON body whose `id`, `card_id`, `rating`, `reviewed_at`, `duration_ms` equal the recorded values, and `queued()` is empty afterwards

#### Scenario: Server card state wins
- **WHEN** review R of card A is queued and `sync(pull = false)` runs while `POST /reviews` answers 201 with a `card` whose stability is 9.99 and due is 2026-12-05T06:00:00Z, different from the locally computed state
- **THEN** after the sync the local card A has stability 9.99 and due 2026-12-05T06:00:00Z

#### Scenario: Push-only sync makes no GET request
- **WHEN** two reviews are queued and `sync(pull = false)` runs against a `MockEngine` answering 201
- **THEN** the engine receives exactly two `POST /reviews` requests and no GET request (a rejection in that sync would force the full pull, see "Rejected reviews are not retried")

#### Scenario: Still-queued reviews are replayed over the server state
- **WHEN** reviews R1 and R2 of card A are queued, `POST /reviews` answers R1 with 201 and card state S, and R2's request fails with a network error
- **THEN** the sync result is `Offline`, R2 is still queued, and local card A equals `Fsrs.reviewCard(S, R2.rating, R2.reviewedAt)`

#### Scenario: A replay answered with 200 drains the queue
- **WHEN** a queued review is answered with 200 (the backend already had it)
- **THEN** it leaves the queue and the local card takes the returned state, as for 201

#### Scenario: Rejected reviews are not retried
- **WHEN** reviews R1, R2, R3 are queued, `sync(pull = false)` runs and the backend answers R1 with 409 `{"detail": {"code": "id_conflict"}}`, R2 with 422 and R3 with 201; then a full `sync()` runs whose `GET /reviews` returns rows with R1's id (the backend's version, rating 4) and R3's id
- **THEN** the first sync sends all three POSTs and ends with 0 queued and 2 rejected, R1's stored reason containing `409`; the full sync sends no `POST /reviews` and ends with 0 queued and 1 rejected (R2), and R1 is a synced row with rating 4

#### Scenario: Transient failures keep the queue in order
- **WHEN** reviews R1 and R2 are queued and the first `POST /reviews` gets a 500, a 429, a 408 or a network error, and a later sync gets 201 for both
- **THEN** the failing sync sends only R1, makes no pull request and leaves R1 and R2 queued; the later sync sends R1 then R2 with bodies identical to the first attempt

#### Scenario: Rejected token stops the sync
- **WHEN** `POST /reviews` (or, with an empty queue, `GET /topics`) answers 401
- **THEN** the sync result is `Unauthorized`, no further request is made, the queue is unchanged, and the status lines say the token was not accepted

#### Scenario: Pull replaces local content
- **WHEN** the store holds topic T, lesson L and cards A and X, and a full sync pulls T (renamed), active lesson L with card A in a new FSRS state, a second active lesson after L with 8 review cards due before the end of today, two reviews of other cards from earlier days, and a session response with `"max_reviews": 5`
- **THEN** the store has T with the new name, card A with the pulled state and the 8 new cards but not X, both reviews as synced, `sessionMaxReviews()` returns 5, and a session built from the store with it holds exactly 5 reviews

#### Scenario: Pull is all or nothing
- **WHEN** a full sync gets 200 for `GET /topics` and `GET /lessons` but 500 for `GET /cards`
- **THEN** the store's topics, lessons, cards, reviews and stored cursor are exactly as before the sync and the result is `ServerError`

#### Scenario: Reviews are pulled with a cursor
- **WHEN** the engine has page size 2, the first full sync gets review pages from `GET /reviews` (the first with 2 rows, the second with 1), and a second full sync follows
- **THEN** every request has `limit=2`; the first sync's first request has no `since`, its second request has `since` equal to the first page's last `created_at`; the second sync's request has `since` 5 minutes before the newest `created_at` received; a row received twice is stored once

#### Scenario: Stuck review cursor
- **WHEN** the engine has page size 2, the first `GET /reviews` page has 2 rows both created at time t, and the second request (`since` = t) again returns 2 rows created at t
- **THEN** the sync stops with error kind `cursor_stuck`, makes no further `GET /reviews` request, and the store is unchanged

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

#### Scenario: Undecryptable token
- **WHEN** a fake `CredentialStore` behaves like the platform store after a failed decryption (its `load()` returns null and it records a `clear()`) and `sync()` runs
- **THEN** the store's `clear()` was called, no request is made and the result is `NotConfigured`

#### Scenario: Empty token field keeps the stored token
- **WHEN** credentials with URL U and token T are stored and `SyncEngine.saveSettings(U, "")` is called, and separately `saveSettings(U, "")` is called with no credentials stored
- **THEN** the first saves successfully and the next request carries `Authorization: Bearer T`; the second returns an error on the token field and stores nothing

#### Scenario: Changing the backend URL resets the review cursor
- **WHEN** a full sync has stored a review cursor, then `saveSettings` is called once with the same URL and once with a different URL, each followed by a full sync
- **THEN** the first following sync's first `GET /reviews` carries `since`; the one after the URL change carries no `since`

#### Scenario: Backend URL and token validation
- **WHEN** `BackendSettings.validate` is given `https://learn.example.org`, `http://minipc.tail1234.ts.net:8000/`, `http://MiniPC.Tail1234.TS.NET.:8000` and a 43-character `token_urlsafe` token; and separately `http://100.101.102.103:8000`, `http://example.org`, `http://ts.net`, `http://evil-ts.net`, `ftp://minipc.tail1234.ts.net`, `https://user@host.ts.net`, `https://host.ts.net/api?x=1`, an empty URL, a 19-character token and a token containing a space
- **THEN** the first set is valid, the second and third URLs both normalised to `http://minipc.tail1234.ts.net:8000`; each value of the second set produces an error on its field

#### Scenario: Token never appears in text
- **WHEN** credentials with token `T` (a fixed 43-character test token) are stored, and syncs end with 401, with a network error and with a 500 whose body contains `T`
- **THEN** `Credentials.toString()`, every `SyncResult.toString()`, the stored last error and every line from `syncStatusLines(status, zone)` do not contain `T`

#### Scenario: Status lines
- **WHEN** `syncStatusLines(status, zone)` is given a status with last sync 2026-12-01T07:30:00Z in zone `Europe/Vilnius`, 3 queued, 1 rejected, last error `offline`, 12 reviews computed on the phone and 12 reported by the server
- **THEN** the lines contain `09:30`, the queued count 3 next to `Strings.syncQueued`, the rejected count 1 next to `Strings.syncRejected`, `Strings.syncErrorOffline`, and both counts 12; with 0 rejected the rejected line is absent

#### Scenario: Backend lists reviews since a time
- **WHEN** reviews were created through `POST /reviews` at three different times and `GET /reviews` is called without `since`, with `since` equal to the second row's `created_at`, and with `limit=1`
- **THEN** the responses are 200 with all three rows ordered by `created_at` then `id`, the last two rows, and only the first row respectively; each row has exactly the fields `id`, `card_id`, `rating`, `reviewed_at`, `duration_ms`, `answer_mode`, `answer_text`, `created_at`, `applied` and `too_fast`

#### Scenario: Invalid review listing
- **WHEN** `GET /reviews` is called with `since=2026-12-01T06:00:00` (no offset), `limit=0` or `limit=1001`
- **THEN** each response is 422 and the error detail names `since` or `limit`

#### Scenario: Review listing needs a token
- **WHEN** `GET /reviews` is sent without a token
- **THEN** the response is 401

#### Scenario: Session response gives the review limit
- **WHEN** `GET /session/today?tz=UTC` is called on a backend started without `SESSION_MAX_REVIEWS`, and on one created with `SESSION_MAX_REVIEWS=5`
- **THEN** the responses have `"max_reviews": 20` and `"max_reviews": 5`

#### Scenario: Cleartext only to the tailnet
- **WHEN** `scripts/check_network_config.py` runs in the `Learn app APK` job on `learnApp/src/androidMain/res/xml/network_security_config.xml`, and its tests run it on fixtures where `base-config` permits cleartext, where a second domain (`example.org`) permits cleartext, where `ts.net` lacks `includeSubdomains="true"`, and where the file is missing
- **THEN** it exits 0 for the repository file and 1 for each fixture, naming the problem
