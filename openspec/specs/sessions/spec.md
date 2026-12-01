# Sessions

## Requirements

### Requirement: FR-01 Today's session
`GET /session/today?tz=<IANA time zone>` SHALL return today's session for the device's local day in that time zone: due reviews up to the day's limit, then one new lesson and its cards. The session SHALL be a function of the stored cards, lessons, topics and review rows, the time zone and the current time only, so the app can compute the same session offline.

- **Today** is the local calendar date of the server's current time in `tz`; the response SHALL give `date` and the day's start and end as UTC instants (`day_start`, `day_end`), so a day can be 23 or 25 hours long. A missing or unknown `tz` MUST be rejected with 422.
- **New lesson:** an `active` lesson with at least one card is *new on a day* when none of its cards has a review with `reviewed_at` before that day's `day_start`; a lesson with such a review is *learned* and its text is not shown again. The session SHALL pick the first new lesson ordered by topic `position`, lesson `position`, lesson `created_at`, lesson `id`, or `null` when none is new. Because the rule looks only at reviews before `day_start`, finishing the lesson during the day MUST NOT bring a second new lesson that day. `new_lesson.cards` SHALL hold the lesson's cards that have no review yet or are due before `day_end`, ordered by `created_at` then `id`.
- **Due reviews** are cards whose lesson is `active` and is not today's new lesson, with `due` before `day_end`, that are either not in state `new`, or in state `new` in a learned lesson (a card added to a lesson Edgar has already studied, such as an explain-back card added by a seed re-import: it is introduced here as a new card, due from its creation, without showing the lesson again), ordered by `due` then card `id`. `reviews_due_total` SHALL give their count. `reviews_done_today` (in the response) is the number of distinct cards, outside today's new lesson, with a review whose `reviewed_at` is within [`day_start`, `day_end`), whatever the status of the card's lesson (the limit measures answers given today). Due cards already reviewed today (for example rated Again and due again in 10 minutes) SHALL always be returned and take no new slot; of the due cards not yet reviewed today, at most `SESSION_MAX_REVIEWS` − `reviews_done_today` (never fewer than 0) SHALL be returned. `reviews` holds both groups together, ordered by `due` then card `id`. `SESSION_MAX_REVIEWS` comes from the environment (default 20, 1–200); any other value MUST stop the backend from starting with `ConfigError` naming the variable.
- **On the phone:** the app SHALL compute the same session — `date`, `day_start`, `day_end`, `reviews` (same cards, same order), `reviews_due_total`, `reviews_done_today` and `new_lesson` (same lesson, same cards) — from its local store with `SessionBuilder.build(snapshot, now, zone, maxReviews)`, using the device time zone, the device clock and the review limit held by the local store (`LocalStore.sessionMaxReviews()`: the value the last sync stored — delivered by FR-19's `max_reviews` — 20 until one is stored). It SHALL count every review row it holds that the backend has accepted or that is still queued, and MUST NOT count reviews the backend rejected. Ties in an `id` order SHALL follow the backend's UUID order, i.e. unsigned byte order, which the app gets by comparing the lowercase canonical id strings (never a signed UUID compare). It applies the backend's 500-row guards to the again-today group and to `new_lesson.cards`.

#### Scenario: Due reviews up to the end of the local day
- **WHEN** the clock is 2026-12-01T08:00:00Z, active cards in state `review` are due 2026-11-30T09:00Z, 2026-12-01T20:00Z and 2026-12-02T09:00Z, and `GET /session/today?tz=Europe/Vilnius` is called
- **THEN** the response is 200 with `"date": "2026-12-01"`, `day_start` 2026-11-30T22:00:00Z, `day_end` 2026-12-01T22:00:00Z, `reviews` holding the first two cards in that order (each with its FSRS fields including `step`), `reviews_due_total` 2 and `reviews_done_today` 0

#### Scenario: Day boundary follows the device time zone
- **WHEN** the clock is 2026-12-01T22:30:00Z and an active review card is due 2026-12-02T21:00:00Z, and the session is requested with `tz=Europe/Vilnius` and with `tz=UTC`
- **THEN** with `Europe/Vilnius` `date` is 2026-12-02 and the card is in `reviews`; with `UTC` `date` is 2026-12-01 and `reviews` is empty

#### Scenario: Daylight-saving day
- **WHEN** the clock is 2026-10-25T12:00:00Z and the session is requested with `tz=Europe/Vilnius`
- **THEN** `day_start` is 2026-10-24T21:00:00Z and `day_end` is 2026-10-25T22:00:00Z (a 25-hour day)

#### Scenario: Missing or unknown time zone
- **WHEN** `GET /session/today` is called without `tz`, or with `tz` set to `Mars/Base`, `Europe`, `+02:00`, `../../etc/passwd`, or a 65-character string
- **THEN** the response is 422 and the error detail names `tz`

#### Scenario: At most 20 reviews by default
- **WHEN** 25 active review cards are due before `day_end`, nothing was reviewed today and `SESSION_MAX_REVIEWS` is unset
- **THEN** `reviews` holds the 20 with the earliest `due` and `reviews_due_total` is 25

#### Scenario: The limit is per local day
- **WHEN** 20 distinct cards outside today's new lesson already have a review today (through `POST /reviews` with Easy, so they are due in days), and 25 other active review cards are due before `day_end`
- **THEN** `reviews` is empty, `reviews_done_today` is 20 and `reviews_due_total` is 25; with 5 cards reviewed today instead of 20, `reviews` holds the 15 earliest-due cards

#### Scenario: Cards rated Again today come back after the cap
- **WHEN** 20 distinct cards outside today's new lesson were reviewed today, 19 with Easy (due in days) and one with Again (state `relearning`, due 10 minutes later), and 25 other active review cards are due before `day_end`
- **THEN** `reviews` holds exactly the Again card, `reviews_done_today` is 20 and `reviews_due_total` is 26

#### Scenario: Reviewing the same card twice counts once
- **WHEN** one card outside today's new lesson was reviewed twice today (Again, then Easy, so it is due in days) and 25 other review cards are due
- **THEN** `reviews_done_today` is 1 and `reviews` holds 19 cards

#### Scenario: Today's lesson cards don't use review slots
- **WHEN** 20 distinct cards outside today's new lesson already have a review today (all rated Easy, so due in days), and a card of today's new lesson was rated Good today (state `learning`, due 10 minutes later)
- **THEN** that card is in `new_lesson.cards` with `"state": "learning"`, it is not in `reviews`, `reviews` is empty, and `reviews_done_today` is 20

#### Scenario: Review limit is configurable
- **WHEN** the app is created with `SESSION_MAX_REVIEWS=5` and 8 review cards are due, or `load_settings` is called with `SESSION_MAX_REVIEWS` set to `0`, `201` or `abc`
- **THEN** `reviews` holds 5 cards; each bad value raises `ConfigError` whose message names `SESSION_MAX_REVIEWS`

#### Scenario: Only active lessons count
- **WHEN** an `inbox` lesson and an `archived` lesson each have new cards and a card in state `review` due yesterday, the `archived` lesson also has a card reviewed today, and no active lesson exists
- **THEN** `reviews` is empty, `reviews_due_total` is 0, `reviews_done_today` is 1 (the archived card's answer still counts) and `new_lesson` is null

#### Scenario: New lesson pick order
- **WHEN** topic T0 has position 0 and topic T1 position 1; lesson B in T1 was created first; lessons A2 and A1 in T0 were created in that order, and their `position` is set through `db_session` to 1 for A2 and 0 for A1 (B gets 0); all are active with new cards
- **THEN** `new_lesson.lesson.id` is A1 and `new_lesson.cards` lists A1's cards; after A1 is archived (`PATCH /lessons/{id}` with `"status": "archived"`) the next request returns A2

#### Scenario: A lesson with a reviewed card is no longer new
- **WHEN** lesson A1 (first in order) has three cards, one rated Easy yesterday through `POST /reviews` and so due in 7 days, lesson A2 follows it with two new cards, and the session is requested today
- **THEN** `new_lesson.lesson.id` is A2 with its two cards, `reviews` holds A1's two cards without a review (state `new`) and not the Easy one, and `reviews_due_total` is 2

#### Scenario: A card added to a learned lesson is reviewed, not re-taught
- **WHEN** every card of lesson L (first in order) was reviewed on earlier days and none is due today, lesson M follows it untouched with three new cards, and an `explain_back` card E is then added to L through `POST /cards`, and the session is requested
- **THEN** `new_lesson.lesson.id` is M with its three cards, `reviews` holds E (state `new`), and `reviews_due_total` is 1

#### Scenario: New cards of learned lessons use review slots
- **WHEN** `SESSION_MAX_REVIEWS` is 2, three learned lessons each gained one new card (created 09:00Z, 09:01Z and 09:02Z on 2026-11-30, each with `due` equal to its creation time), no review was given today, and the session is requested on 2026-12-01
- **THEN** `reviews` holds the two cards created first, `reviews_due_total` is 3 and `reviews_done_today` 0

#### Scenario: An untouched lesson keeps all its cards
- **WHEN** lesson A1 (first in order) has three cards and none has a review, and the session is requested
- **THEN** `new_lesson.lesson.id` is A1, `new_lesson.cards` holds its three cards, and `reviews` holds none of them

#### Scenario: One new lesson per day
- **WHEN** every card of A1 was reviewed today through `POST /reviews` with Easy (each now due in days), and the session is requested again today, then again with the clock moved to tomorrow
- **THEN** today's response still has A1 as `new_lesson` with `cards` empty; tomorrow's response has A2

#### Scenario: Lessons without cards are skipped
- **WHEN** the first lesson in order is active with no cards and the second has a new card
- **THEN** `new_lesson.lesson.id` is the second lesson

#### Scenario: Nothing to learn
- **WHEN** no active lesson has cards
- **THEN** the response is 200 with `reviews` empty, `reviews_due_total` 0, `reviews_done_today` 0 and `new_lesson` null

#### Scenario: Session needs a token
- **WHEN** `GET /session/today?tz=UTC` is sent without a token
- **THEN** the response is 401

#### Scenario: App builds the session offline
- **WHEN** `SessionBuilder.build` gets a snapshot with the cards of "Due reviews up to the end of the local day", `now` 2026-12-01T08:00:00Z, zone `Europe/Vilnius` and `maxReviews` 20
- **THEN** the session has date 2026-12-01, day start 2026-11-30T22:00:00Z, day end 2026-12-01T22:00:00Z, `reviews` the first two cards in that order, `reviewsDueTotal` 2 and `reviewsDoneToday` 0

#### Scenario: App day boundary and daylight saving
- **WHEN** `SessionBuilder.build` runs with the data and times of "Day boundary follows the device time zone" (zones `Europe/Vilnius` and `UTC`) and of "Daylight-saving day"
- **THEN** it gives the same `date`, `reviews`, `day_start` and `day_end` as those scenarios state for the backend

#### Scenario: App applies the per-day limit
- **WHEN** `SessionBuilder.build` runs with `maxReviews` 20 on the data of "At most 20 reviews by default", "The limit is per local day", "Cards rated Again today come back after the cap" and "Reviewing the same card twice counts once", the reviews of today being review rows in the snapshot
- **THEN** each result's `reviews`, `reviewsDueTotal` and `reviewsDoneToday` equal those scenarios' expected values (20 / 25; empty / 20 / 25 and 15 cards; only the Again card / 20 / 26; 1 and 19 cards)

#### Scenario: App limit comes from the local store
- **WHEN** 8 review cards are due and no review limit has been stored, and again after `replaceContent` stored a limit of 5
- **THEN** `LocalStore.sessionMaxReviews()` is 20 and the session built with it has 8 reviews the first time; it is 5 and the session has 5 reviews the second time

#### Scenario: Queued reviews count, rejected ones don't
- **WHEN** 25 review cards are due, 3 other cards were reviewed today with Easy through `recordReview` (so due in days) and are still queued, and 2 more cards have Easy reviews today that were marked rejected with `markRejected` (their cards due in days)
- **THEN** `reviewsDoneToday` is 3 and `reviews` holds 17 cards

#### Scenario: App picks the same new lesson
- **WHEN** `SessionBuilder.build` runs on the data of "New lesson pick order", "A lesson with a reviewed card is no longer new", "A card added to a learned lesson is reviewed, not re-taught", "New cards of learned lessons use review slots", "An untouched lesson keeps all its cards", "One new lesson per day", "Lessons without cards are skipped", "Today's lesson cards don't use review slots", "Only active lessons count" and "Nothing to learn"
- **THEN** `newLesson`, its cards, `reviews` and the counts equal what those scenarios state for the backend (A1 then A2 after archiving; A2 as the new lesson with A1's two unreviewed cards in `reviews`; M as the new lesson with E in `reviews`; the two earliest of three new cards with a total of 3; A1 with its three cards; A1 with no cards today and A2 tomorrow; the second lesson; the learning card in the lesson and not in `reviews`; null, empty and `reviewsDoneToday` 1; null and empty with zero counts)

#### Scenario: App breaks id ties like the backend
- **WHEN** two due cards have the same `due` and two candidate lessons tie on topic position, position and `created_at`, with ids `80000000-0000-4000-8000-000000000000` and `7fffffff-ffff-4fff-bfff-ffffffffffff`
- **THEN** `SessionBuilder.build` lists the `7fffffff-…` card first and picks the `7fffffff-…` lesson, as Postgres orders `uuid` by unsigned bytes

#### Scenario: App counts reviews in inactive lessons
- **WHEN** two cards of a lesson that was then archived were reviewed today with Easy, and 25 other review cards are due
- **THEN** `reviewsDoneToday` is 2, `reviewsDueTotal` is 25 and `reviews` holds the 18 earliest-due cards
