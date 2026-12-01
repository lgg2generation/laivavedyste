# Sync

## Requirements

### Requirement: FR-10 Reviews work offline
The app SHALL keep a local copy of topics, lessons, cards with their FSRS state, and review rows, and SHALL let a review be recorded without any connection to the backend. Recording a review SHALL store it with a client-generated version-4 UUID, the device time truncated to whole milliseconds and the answer fields, SHALL schedule the card on the device with `Fsrs.reviewCard`, a Kotlin port of FR-02's scheduler that MUST reproduce every case of `backend/tests/fixtures/fsrs_cases.json`, and SHALL queue the review for upload in the order recorded. A review whose time is earlier than the card's last review SHALL be stored with `applied` false without changing the card, as on the backend.

The local store SHALL let a sync (FR-19) apply what the backend returns: marking a queued review synced SHALL only change that review row, and SHALL leave a row that is not queued alone; setting a card to a server state SHALL write that state and then re-apply the card's still-queued reviews on top in recorded order, each with the history rule above (a queued review older than the card's last review leaves the card unchanged); replacing the content SHALL remove local topics, lessons and cards missing from the new content, upsert review rows by `id` with the server's values, store the review limit, and re-apply queued reviews; a pulled review whose `id` matches a local queued or rejected row SHALL replace it as a synced row, so it is no longer re-applied, sent or counted as rejected; a review marked rejected SHALL leave the queue for good.

#### Scenario: App matches the shared FSRS fixture
- **WHEN** `FsrsFixtureTest` parses the generated `FSRS_CASES_JSON` (built by Gradle from `backend/tests/fixtures/fsrs_cases.json`) and feeds every case to `Fsrs.reviewCard`
- **THEN** state, step, due, last review, reps and lapses equal the expected values exactly and stability and difficulty within 1e-9, `fsrs_version` is `6.3.4`, the parameters, retention, steps and maximum interval equal `Fsrs`'s constants, and every coverage kind (`new`, `learning`, `review`, `relearning` × `rating-1`…`rating-4`, `short-term`, `long-term`, `early`, `overdue-100d`, `max-interval`) has a case; otherwise the test fails naming the case or kind

#### Scenario: Kotlin port rejects a bad rating
- **WHEN** `Fsrs.reviewCard` is called with rating 0 or 5
- **THEN** it throws `IllegalArgumentException`

#### Scenario: Offline review is scheduled and queued
- **WHEN** the in-memory store holds a new card C and `recordReview(C, rating = 3, reviewedAt = 2026-12-01T06:00:00.123456Z, durationMs = 4200)` is called
- **THEN** card C has state `learning`, step 1, stability 2.3065, `reps` 1 and due 2026-12-01T06:10:00.123Z; `queued()` returns one review with a version-4 UUID, card C, rating 3, `reviewedAt` 2026-12-01T06:00:00.123Z, `applied` true and `tooFast` false

#### Scenario: Queue keeps the recorded order
- **WHEN** reviews of cards A, B and A are recorded in that order, the second one with `durationMs` 2999
- **THEN** `queued()` returns them in that order, the second with `tooFast` true

#### Scenario: Older offline review is history only
- **WHEN** card C's `last_review` is 2026-12-01T06:00:00Z and a review of C at 2026-11-30T06:00:00Z is recorded
- **THEN** the review is queued with `applied` false and card C's FSRS fields are unchanged

#### Scenario: Review of an unknown card
- **WHEN** `recordReview` is called with a card id the store does not hold
- **THEN** it throws `IllegalArgumentException` and nothing is queued

#### Scenario: Marking a review synced changes only the review
- **WHEN** review R1 of card A is queued and `markSynced(serverReview)` is called with R1's id, `applied` false and `too_fast` true
- **THEN** `queued()` is empty, R1's row has sync state `synced` with `applied` false, `too_fast` true and the server's `created_at`, and card A's FSRS fields are exactly as before the call; called for a rejected row instead, the row stays `rejected`

#### Scenario: Server state with queued reviews replayed on top
- **WHEN** reviews R1 and R2 of card A are queued, `markSynced` is called for R1 and `applyServerCard` sets A to a server state S whose stability differs from the local one
- **THEN** local card A equals `Fsrs.reviewCard(S, R2.rating, R2.reviewedAt)` and `queued()` holds only R2; after `markSynced` for R2, `applyServerCard(S2)` leaves A equal to S2

#### Scenario: Queued review older than the server's last review is replayed as history
- **WHEN** review R of card A at 2026-11-30T06:00:00Z is queued and `applyServerCard` sets A to a server state S with `last_review` 2026-12-01T06:00:00Z
- **THEN** local card A equals S, R is still queued and R's row has `applied` false

#### Scenario: Replacing content
- **WHEN** the store holds topic T, lesson L, cards A and X, a synced review row P and a queued review r of card A, and `replaceContent` is called with T renamed, L, card A in state S, a new card B, two review rows (one with P's id and a changed `applied`, one new) and a review limit of 5
- **THEN** the store has T with the new name, cards A and B but not X, card A equal to `Fsrs.reviewCard(S, r.rating, r.reviewedAt)`, P once with the new `applied`, the new row as synced, r still queued, and `sessionMaxReviews()` 5

#### Scenario: Pulled review settles a queued or rejected row
- **WHEN** review R1 of card A is queued, review R2 of card B is rejected, and `replaceContent` is called with card A in state S, card B, and review rows with R1's and R2's ids
- **THEN** `queued()` is empty, `status()` reports 0 queued and 0 rejected, R1 and R2 are synced rows, and card A equals S (R1 is not re-applied)

#### Scenario: Rejected reviews leave the queue
- **WHEN** reviews R1 and R2 are queued and `markRejected(R1, "409 id_conflict")` is called
- **THEN** `queued()` holds only R2, and `status()` reports 1 queued and 1 rejected

#### Scenario: Replacing content is all or nothing
- **WHEN** `replaceContent` is called with a repeated topic id, a repeated card id, or a repeated review id
- **THEN** the call fails (`IllegalArgumentException` for the review rows) and the store's snapshot, cards, queue and review limit are exactly as before
