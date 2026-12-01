## ADDED Requirements

### Requirement: FR-01 Today's session
`GET /session/today?tz=<IANA time zone>` SHALL return today's session for the device's local day in that time zone: first the due reviews, then one new lesson and its new cards.

- **Today** is the local calendar date of the server's current time in `tz`; the response SHALL give `date` and the day's start and end as UTC instants (`day_start`, `day_end`), so a day can be 23 or 25 hours long. A missing or unknown `tz` MUST be rejected with 422.
- **Due reviews** are cards not in state `new`, whose lesson is `active`, with `due` before `day_end`, ordered by `due` then card `id`, at most `SESSION_MAX_REVIEWS` of them (env, default 20, 1–200; any other value MUST stop the backend from starting with `ConfigError` naming the variable). `reviews_due_total` SHALL give the count before the limit.
- **New lesson:** an `active` lesson is *new on a day* when at least one of its cards has no review with `reviewed_at` before that day's `day_start`. The session SHALL pick the first new lesson ordered by topic `position`, lesson `position`, lesson `created_at`, lesson `id`, and return it with its cards that have no review yet (possibly none), or `null` when no lesson is new. Lessons without cards are never picked. Because the rule looks at reviews before `day_start` only, finishing the lesson during the day MUST NOT bring a second new lesson that day.

#### Scenario: Due reviews up to the end of the local day
- **WHEN** the clock is 2026-12-01T08:00:00Z, active cards in state `review` are due 2026-11-30T09:00Z, 2026-12-01T20:00Z and 2026-12-02T09:00Z, and `GET /session/today?tz=Europe/Vilnius` is called
- **THEN** the response is 200 with `"date": "2026-12-01"`, `day_start` 2026-11-30T22:00:00Z, `day_end` 2026-12-01T22:00:00Z, `reviews` holding the first two cards in that order (each with its FSRS fields including `step`), and `reviews_due_total` 2

#### Scenario: Day boundary follows the device time zone
- **WHEN** the clock is 2026-12-01T22:30:00Z and an active review card is due 2026-12-02T21:00:00Z, and the session is requested with `tz=Europe/Vilnius` and with `tz=UTC`
- **THEN** with `Europe/Vilnius` `date` is 2026-12-02 and the card is in `reviews`; with `UTC` `date` is 2026-12-01 and `reviews` is empty

#### Scenario: Daylight-saving day
- **WHEN** the clock is 2026-10-25T12:00:00Z and the session is requested with `tz=Europe/Vilnius`
- **THEN** `day_start` is 2026-10-24T21:00:00Z and `day_end` is 2026-10-25T22:00:00Z (a 25-hour day)

#### Scenario: Missing or unknown time zone
- **WHEN** `GET /session/today` is called without `tz`, with `tz=Mars/Base`, with `tz=+02:00`, or with `tz=../../etc/passwd`
- **THEN** the response is 422 and the error detail names `tz`

#### Scenario: At most 20 reviews by default
- **WHEN** 25 active review cards are due before `day_end` and `SESSION_MAX_REVIEWS` is unset
- **THEN** `reviews` holds the 20 with the earliest `due` and `reviews_due_total` is 25

#### Scenario: Review limit is configurable
- **WHEN** the app is created with `SESSION_MAX_REVIEWS=5` and 8 review cards are due, or `load_settings` is called with `SESSION_MAX_REVIEWS` set to `0`, `201` or `abc`
- **THEN** `reviews` holds 5 cards; each bad value raises `ConfigError` whose message names `SESSION_MAX_REVIEWS`

#### Scenario: Only active lessons count
- **WHEN** an `inbox` lesson and an `archived` lesson each have new cards and a card in state `review` due yesterday, and no active lesson exists
- **THEN** `reviews` is empty, `reviews_due_total` is 0 and `new_lesson` is null

#### Scenario: New lesson pick order
- **WHEN** topic T0 has position 0 and topic T1 position 1; lesson B in T1 (position 0) was created first; in T0 lesson A2 has position 1 and lesson A1 position 0, with A2 created before A1; all are active with new cards
- **THEN** `new_lesson.lesson.id` is A1 and `new_lesson.cards` lists A1's cards; after A1 is archived (`PATCH /lessons/{id}` with `"status": "archived"`) the next request returns A2

#### Scenario: Lesson stays new until every card has a review
- **WHEN** lesson A1 (first in order) has three cards, one reviewed yesterday, and the session is requested today
- **THEN** `new_lesson.lesson.id` is A1 and `new_lesson.cards` holds exactly its two cards without a review

#### Scenario: One new lesson per day
- **WHEN** every card of A1 was reviewed today through `POST /reviews` and the session is requested again today, then again with the clock moved to tomorrow
- **THEN** today's response still has A1 as `new_lesson` with `cards` empty; tomorrow's response has A2

#### Scenario: Lessons without cards are skipped
- **WHEN** the first lesson in order is active with no cards and the second has a new card
- **THEN** `new_lesson.lesson.id` is the second lesson

#### Scenario: Nothing to learn
- **WHEN** no active lesson has cards
- **THEN** the response is 200 with `reviews` empty, `reviews_due_total` 0 and `new_lesson` null

#### Scenario: Session needs a token
- **WHEN** `GET /session/today?tz=UTC` is sent without a token
- **THEN** the response is 401
