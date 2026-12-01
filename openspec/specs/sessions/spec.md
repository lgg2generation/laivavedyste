# Sessions

## Requirements

### Requirement: FR-01 Today's session
`GET /session/today?tz=<IANA time zone>` SHALL return today's session for the device's local day in that time zone: due reviews up to the day's limit, then one new lesson and its cards. The session SHALL be a function of the stored cards, lessons, topics and review rows, the time zone and the current time only, so the app can compute the same session offline.

- **Today** is the local calendar date of the server's current time in `tz`; the response SHALL give `date` and the day's start and end as UTC instants (`day_start`, `day_end`), so a day can be 23 or 25 hours long. A missing or unknown `tz` MUST be rejected with 422.
- **New lesson:** an `active` lesson with at least one card is *new on a day* when at least one of its cards has no review with `reviewed_at` before that day's `day_start`. The session SHALL pick the first new lesson ordered by topic `position`, lesson `position`, lesson `created_at`, lesson `id`, or `null` when none is new. Because the rule looks only at reviews before `day_start`, finishing the lesson during the day MUST NOT bring a second new lesson that day. `new_lesson.cards` SHALL hold the lesson's cards that have no review yet or are due before `day_end`, ordered by `created_at` then `id`.
- **Due reviews** are cards not in state `new`, whose lesson is `active` and is not today's new lesson, with `due` before `day_end`, ordered by `due` then card `id`. `reviews_due_total` SHALL give their count. `reviews_done_today` (in the response) is the number of distinct cards, outside today's new lesson, with a review whose `reviewed_at` is within [`day_start`, `day_end`), whatever the status of the card's lesson (the limit measures answers given today). Due cards already reviewed today (for example rated Again and due again in 10 minutes) SHALL always be returned and take no new slot; of the due cards not yet reviewed today, at most `SESSION_MAX_REVIEWS` − `reviews_done_today` (never fewer than 0) SHALL be returned. `reviews` holds both groups together, ordered by `due` then card `id`. `SESSION_MAX_REVIEWS` comes from the environment (default 20, 1–200); any other value MUST stop the backend from starting with `ConfigError` naming the variable.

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

#### Scenario: Lesson stays new until every card has a review
- **WHEN** lesson A1 (first in order) has three cards, one rated Easy yesterday through `POST /reviews` and so due in 7 days, and the session is requested today
- **THEN** `new_lesson.lesson.id` is A1 and `new_lesson.cards` holds exactly its two cards without a review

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
