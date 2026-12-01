# Design: add-daily-session

Builds on `add-fsrs-scheduling` (#3: `POST /reviews`, `cards.step`, `reviews.applied`, `learn_backend.clock.get_now`) and `add-seed-content` (#4: `lessons.position`; API-created lessons get max + 1 in their topic).

## 1. Time zone and day window

`tz` query parameter, required, an IANA name of at most 64 characters, resolved with `zoneinfo.ZoneInfo`. `day_window` turns every lookup failure into `ValueError`, which the route answers with 422 on `tz`: `ZoneInfoNotFoundError`, `ValueError` (absolute or relative paths, empty name) and any other `OSError` from the lookup — e.g. `tz=Europe`, which names a directory in the tz database and raises `IsADirectoryError` rather than `ZoneInfoNotFoundError` on some systems. A query parameter rather than a header: visible in logs and trivially testable; the app (#5) sends `TimeZone.currentSystemDefault().id`.

Day window (stdlib `learn_backend.days.day_window(now, tz_name) -> DayWindow(date, start, end)`): `date = now.astimezone(zone).date()`, `start = datetime.combine(date, time(0), zone)`, `end` the same for `date + 1`, both converted to UTC. A midnight skipped by a DST jump resolves by `zoneinfo`'s `fold=0` rule; no zone Edgar uses has one.

The Docker image (`python:3.12-slim`) ships the system tz database; the CI "Image" step gains `docker run --rm learn-backend python -c "import zoneinfo; zoneinfo.ZoneInfo('Europe/Vilnius')"` so a base-image change that drops it fails the build. Only the local unit tests that need a real zone (Vilnius, UTC boundaries, DST) skip, with a clear reason, when `zoneinfo.ZoneInfo("Europe/Vilnius")` raises `ZoneInfoNotFoundError` (no tzdata in the sandbox); CI has tzdata, so they always run there. The invalid-name cases (`../../etc/passwd`, empty, 65 characters, `+02:00`) fail before any tz data is read and always run.

## 2. Today's new lesson

Order: `topics.position, lessons.position, lessons.created_at, lessons.id`. Only `active` lessons; cards of `inbox` and `archived` lessons appear nowhere in the session.

A lesson is *new on a day* when it has a card with no review before `day_start`:

```sql
EXISTS (SELECT 1 FROM cards c WHERE c.lesson_id = l.id
        AND NOT EXISTS (SELECT 1 FROM reviews r WHERE r.card_id = c.id AND r.reviewed_at < :day_start))
```

Why "as of the day's start": a lesson started yesterday and finished today stays today's lesson (with fewer or no cards) instead of the next lesson appearing — one new lesson per day without storing a "today's lesson" row, and a rule the phone can evaluate offline from its own copy of cards and reviews. The one way to see two new lessons in a day is adding content that sorts earlier after finishing today's lesson; acceptable for one user.

`new_lesson.cards` = the lesson's cards with no review at all, plus its cards due before `day_end` (learning steps rated earlier today), ordered `created_at, id`. A card of today's lesson that graduated to a later day is not returned.

## 3. Due reviews and the per-day limit

The design doc's first unlock needs "today's session", capped at 20 reviews by default. The cap is per local day, not per request, so a session cannot be refilled by calling the endpoint again:

```
excluded      = cards of today's new lesson
reviewed_today= DISTINCT r.card_id over reviews r with day_start <= r.reviewed_at < day_end, r.card_id NOT IN excluded
due           = cards c JOIN lessons l: l.status = 'active', c.state <> 'new', c.due < day_end, c NOT IN excluded
done_today    = count(reviewed_today)
limit         = max(0, SESSION_MAX_REVIEWS - done_today)
again         = due WHERE c.id IN reviewed_today                          -- all of them, no slot used
fresh         = due WHERE c.id NOT IN reviewed_today ORDER BY c.due, c.id LIMIT limit
reviews       = (again ∪ fresh) ORDER BY c.due, c.id
```

A card already reviewed today that is due again before `day_end` (rated Again → relearning step, or a learning step) was already counted in `done_today`; giving it a second slot would drop it once the cap is reached and leave Edgar a card he just failed. So it is always returned and the cap limits only cards not yet seen today.

`done_today` counts every review row in the window, `applied` or history-only: both are answers Edgar gave today. It also counts reviews of cards whose lesson is `inbox` or `archived` (orchestrator decision during implementation): the limit measures answers given today, not where the card lives. Note for #5: to count offline, the phone needs today's review rows of those cards too, not only of active lessons. Cards of today's new lesson neither use review slots nor appear in `reviews`; they are returned under `new_lesson.cards`, so the lesson's learning steps never compete with old cards for the 20 slots.

Response:

```json
{
  "date": "2026-12-01",
  "tz": "Europe/Vilnius",
  "day_start": "2026-11-30T22:00:00Z",
  "day_end": "2026-12-01T22:00:00Z",
  "reviews_due_total": 2,
  "reviews_done_today": 0,
  "reviews": [CardOut, ...],
  "new_lesson": {"lesson": LessonOut, "cards": [CardOut, ...]} | null
}
```

Queries live in `learn_backend/sessions.py` (SQLAlchemy 2 `select()`); `ix_cards_due` and `ix_reviews_card_id_reviewed_at` cover them.

**Order and ties.** Every ordering ends in `id`, compared as Postgres compares `uuid`: unsigned bytes, which equals comparing the lowercase hex strings. Note for #5: Kotlin's (and Java's) `UUID.compareTo` compares the two halves as *signed* longs, so the phone must sort by the lowercase string (or unsigned bytes), never by `UUID.compareTo`.

**Bounds.** `again` and `new_lesson.cards` have no slot limit by design; both are capped at 500 rows (`sessions.MAX_UNCAPPED_ROWS`) only as a guard against a runaway response. One user answering more than 500 cards in a day, or a lesson with more than 500 cards, is not expected.

**Consistency.** The route runs several queries under Postgres's default READ COMMITTED, so a review stored by another request between them can make `reviews_done_today`, `reviews_due_total` and `reviews` disagree by that one review for that one response. Harmless for building a session; note for #7: whatever decides "session done" must not rely on these numbers being one snapshot (use one REPEATABLE READ transaction or recompute from rows). What "session done" means for the gate is #6/#7's concern.

## 4. Configuration

`SESSION_MAX_REVIEWS` (int 1–200, default 20 when unset or empty) is read by `load_settings` into `Settings.session_max_reviews`; other values raise `ConfigError` naming the variable without its value. Compose passes `SESSION_MAX_REVIEWS: ${SESSION_MAX_REVIEWS:-20}` to `api`, and `.env.example` lists it (the SEC-02 "Example lists every variable" test enforces that). An env var, not a settings table: there is no settings API and no admin screen for it yet. Note for #5: computing the session offline needs this value on the phone; #5 decides how it gets there (a settings route or a field in this response).

## 5. Tests

| Seam | Where | Runs |
|---|---|---|
| `days.day_window` | `tests/unit/test_fr01_days.py` (skips without tzdata) | local + CI |
| `load_settings` | `tests/unit/test_fr01_settings.py` | local + CI |
| `GET /session/today` | `tests/api/test_fr01_session.py` (clock overridden; reviews seeded through `POST /reviews`; `lessons.position` set through `db_session`) | CI |
