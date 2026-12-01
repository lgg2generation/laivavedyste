# Design: add-fsrs-sessions

## 1. FSRS implementation: a stdlib port of py-fsrs 6.3.4, with py-fsrs as the CI oracle

**Options**

| | py-fsrs in production | Own stdlib port, py-fsrs as oracle (chosen) |
|---|---|---|
| Correctness | Reference code | Must match the reference, checked in CI on every push |
| Testable in the sandbox | No: no PyPI here, and downloaded code is not run locally | Yes: `python3 -m pytest tests/unit` |
| Shared fixture | Can be computed only in CI, then copied back by hand | Generated locally from the port, checked against py-fsrs in CI |
| Our state model | Needs a mapping layer anyway (py-fsrs 6 has no `New` state, no `reps`/`lapses`) | The mapping is part of the port |
| Kotlin port (#5) | Ported from py-fsrs source | Ported from ~150 lines we own, in the same shape |

ADR-0001 says "py-fsrs on the backend, a small Kotlin port in the app, both checked against one shared fixture". The chosen option keeps py-fsrs as the reference the other two are checked against, but runs our own port in production. Task 3 updates the ADR-0001 Scheduling row to say so. **Open decision for Edgar** (does not block the change: the oracle test makes both options behave the same).

**Pinned reference:** `fsrs==6.3.4` (released 2026-11-29) in the `dev` dependency group only. Exact pin, not `~=`: the fixture is numeric, and the oracle test also asserts `importlib.metadata.version("fsrs") == fixture["fsrs_version"]`, so a version bump is a deliberate fixture regeneration.

**Scheduler settings** (py-fsrs `Scheduler` defaults except fuzzing):

- `parameters` = py-fsrs 6.3.4 `DEFAULT_PARAMETERS` (FSRS-6, 21 values): `0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542`
- `desired_retention` 0.9; `learning_steps` (1 min, 10 min); `relearning_steps` (10 min); `maximum_interval` 36500 days
- `enable_fuzzing = False`. Fuzz is random; with it the backend, the Kotlin port and the fixture could not agree. A single user does not need load spreading.

**Port rules** (what `learn_backend/scheduler.py` must reproduce; the Kotlin port in #5 follows the same list):

- `DECAY = -w[20]`, `FACTOR = 0.9 ** (1 / DECAY) - 1`; stability floor 0.001; difficulty clamped to [1, 10].
- Elapsed days = `(reviewed_at - last_review).days`, i.e. floor of whole 24-hour periods (Kotlin: `floorDiv(seconds, 86400)`). Under 1 day → short-term stability (`w17`, `w18`, `w19`; factor ≥ 1 for Hard/Good/Easy); otherwise recall/forget stability with retrievability `(1 + FACTOR * max(0, days) / S) ** DECAY`.
- Initial stability `w[rating-1]`; initial difficulty `w4 - e^(w5 (rating-1)) + 1` clamped; next difficulty = linear damping then mean reversion toward the unclamped initial Easy difficulty (`w7`), clamped.
- Next interval = `round(S / FACTOR * (0.9 ** (1/DECAY) - 1))` days, min 1, max 36500. Python's `round` is **round-half-even** (Kotlin: `Math.rint`).
- Learning/relearning: Again → step 0, first step; Hard at step 0 → mean of the first two steps (5 min 30 s) for learning, 1.5 × the only step (15 min) for relearning, otherwise the current step; Good → next step, or graduate to `review` after the last step; Easy → graduate. A Review card rated Again → `relearning` step 0.
- `due = reviewed_at + interval`, `last_review = reviewed_at`, all in UTC.
- Our additions (not in py-fsrs): state `new` is py-fsrs `Learning` with step 0 and no stability/difficulty; `reps += 1` on every review; `lapses += 1` when the card was in `review` and the rating is Again.

**Interface** (stdlib, frozen dataclasses):

```python
@dataclass(frozen=True)
class FsrsCard:
    state: str            # "new" | "learning" | "review" | "relearning"
    step: int | None
    stability: float | None
    difficulty: float | None
    due: datetime         # aware, UTC
    last_review: datetime | None
    reps: int
    lapses: int

def review_card(card: FsrsCard, rating: int, reviewed_at: datetime) -> FsrsCard: ...
```

`reviewed_at` must be timezone-aware (any offset; converted to UTC); a naive datetime or a rating outside 1–4 raises `ValueError`.

## 2. Shared fixture `backend/tests/fixtures/fsrs_cases.json`

Produced by `backend/tests/fixtures/gen_fsrs_cases.py` (stdlib; imports `learn_backend.scheduler`; deterministic; `python3 tests/fixtures/gen_fsrs_cases.py > tests/fixtures/fsrs_cases.json` from `backend/` with `PYTHONPATH=src`). Committed. Checked in three places:

1. `tests/unit/test_fr02_fsrs_fixture.py` (local + CI): every case reproduces through `review_card` (exact state/step/due/last_review/reps/lapses, stability/difficulty within 1e-9); the coverage kinds below are present; regenerating gives the committed file byte for byte (no hand edits).
2. `tests/oracle/test_fr02_fsrs_oracle.py` (CI only; imports `fsrs`): every case through `fsrs.Scheduler(enable_fuzzing=False)` (stability/difficulty within 1e-6, the rest exact; `reps`/`lapses` are ours and not compared); parameters equal py-fsrs defaults; 200 random sequences (seed 20261201, 1–12 reviews each, ratings 1–4, gaps from 0 s to 120 days) give the same state after each step from both implementations. `tests/oracle/` imports `fsrs` at module level so a missing dependency fails, never skips.
3. Change #5: the Kotlin port's `commonTest` reads the same file.

**Format**

```json
{
  "fsrs_version": "6.3.4",
  "parameters": [0.212, "… 21 values"],
  "desired_retention": 0.9,
  "learning_steps_s": [60, 600],
  "relearning_steps_s": [600],
  "maximum_interval_days": 36500,
  "cases": [
    {
      "name": "review-again-10d",
      "kinds": ["review", "rating-1", "long-term"],
      "card": {"state": "review", "step": null, "stability": 10.0, "difficulty": 5.0,
               "due": "2026-12-01T06:00:00Z", "last_review": "2026-11-21T06:00:00Z",
               "reps": 4, "lapses": 0},
      "rating": 1,
      "reviewed_at": "2026-12-01T06:00:00Z",
      "expected": {"state": "relearning", "step": 0, "stability": 1.3919869729546932,
                   "difficulty": 8.341762369296838, "due": "2026-12-01T06:10:00Z",
                   "last_review": "2026-12-01T06:00:00Z", "reps": 5, "lapses": 1}
    }
  ]
}
```

(Values in the example are the real FSRS-6 results for that input.) Times are UTC, whole seconds, `Z` suffix; floats are written with `repr` so they round-trip. Inputs are chosen so every due is a whole second.

**Coverage kinds** (the unit test fails if one is missing): `new`, `learning`, `review`, `relearning` × `rating-1`…`rating-4`; `short-term` (< 1 day since last review) and `long-term`; `early` (review card reviewed ≥ 1 day before due); `overdue-100d`; `max-interval` (stability large enough to hit 36500). Cases come from (a) hand-built input cards and (b) chains: a new card reviewed through a fixed rating/gap sequence, each step emitted as one case, so states reached by real use are covered. About 60 cases.

## 3. Schema (Alembic revision `0003_fsrs_sessions`)

Change #4 `add-seed-content` lands first and adds revision `0002` (`lessons.position`, `seed_key`). This change's revision has id `0003` and `down_revision = "0002"`; if #4's revision id differs when this change lands, re-point `down_revision` at it.

| Table | Change |
|---|---|
| `cards` | add `step int null`; check `step IS NULL OR step >= 0`; check `(state IN ('learning','relearning')) = (step IS NOT NULL)` |
| `reviews` | add `too_fast boolean not null default false` |

No existing row breaks the checks: before this change every card is `new` (no API wrote FSRS state). `downgrade()` drops both columns and checks; CI runs up → down → up as before. `models.py` mirrors it (the drift test compares them). `CardOut` gains `step`; FSRS fields stay unwritable through `/cards` (`extra="forbid"`), so the FR-04 delta only adds `step` to the list.

`too_fast` = `duration_ms < 3000` at the time of the review (constant `MIN_COUNTED_DURATION_MS = 3000` in `scheduler.py`). It is stored rather than recomputed so a later threshold change does not rewrite history. FR-07's other rule (multiple choice counts half) needs only the card type, which is already stored; the blocker change (#7) decides what counts.

## 4. `POST /reviews`

Request (`extra="forbid"`):

| Field | Type | Rule |
|---|---|---|
| `id` | UUID | client-generated; idempotency key (offline sync in #5) |
| `card_id` | UUID | existing card, else 422 on `card_id` |
| `rating` | int | 1–4 |
| `reviewed_at` | datetime with offset (`AwareDatetime`) | ≤ server now + 5 min, else 422; ≥ card `last_review`, else 409 |
| `duration_ms` | int | 0–86 400 000 |
| `answer_mode` | `typed` \| `spoken` \| `choice` \| null | |
| `answer_text` | string ≤ 20 000 \| null | stored as given (data, never instructions) |

Response: `{"review": ReviewOut, "card": CardOut}`; 201 when stored, 200 for an identical replay.

Flow in one transaction:

1. `SELECT … FROM reviews WHERE id = :id`. If found: same `card_id`, `rating`, `reviewed_at` (same instant), `duration_ms`, `answer_mode`, `answer_text` → 200 with the stored review and the card as it is now; anything different → 409. Nothing changes.
2. `SELECT … FROM cards WHERE id = :card_id FOR UPDATE` (serialises two reviews of one card). Missing → 422.
3. `reviewed_at < card.last_review` → 409 (`review is older than the card's last review`). Out-of-order replays would otherwise corrupt the state; #5 sends its queue in order.
4. `review_card(...)`, write the new state to the card, insert the review with `too_fast`, commit.
5. A primary-key clash at commit (the same `id` sent twice at once) → roll back and go to step 1.

Reviews are accepted for cards in any lesson status: an offline review of a card whose lesson was archived meanwhile must not be lost.

The server's "now" comes from `learn_backend.clock.get_now` (a FastAPI dependency returning `datetime.now(UTC)`), overridden in API tests. The same dependency feeds `GET /session/today`.

## 5. `GET /session/today`

`tz` query parameter, required, an IANA name of at most 64 characters, resolved with `zoneinfo.ZoneInfo`; `ZoneInfoNotFoundError` or `ValueError` (paths, empty) → 422 on `tz`. A query parameter rather than a header: it is visible in logs and trivially testable, and the app (#5) sends `TimeZone.currentSystemDefault().id`.

Day window (stdlib `learn_backend.days.day_window(now, tz_name) -> DayWindow(date, start, end)`): `date = now.astimezone(zone).date()`, `start = datetime.combine(date, time(0), zone)`, `end` the same for `date + 1`, both converted to UTC. Midnight in a zone where midnight is skipped by a DST jump is resolved by `zoneinfo`'s `fold=0` rule; no zone Edgar uses has that.

The Docker image (`python:3.12-slim`) ships the system tz database; the CI "Image" step gains `docker run --rm learn-backend python -c "import zoneinfo; zoneinfo.ZoneInfo('Europe/Vilnius')"` so a base-image change that drops it fails the build.

Queries (`learn_backend/sessions.py`, SQLAlchemy 2 `select()`):

- **Reviews:** `cards JOIN lessons` where `lessons.status = 'active'` (cards of `inbox` and `archived` lessons are skipped), `cards.state <> 'new'`, `cards.due < :day_end`, ordered `cards.due, cards.id`, `LIMIT :max`; plus a `count(*)` of the same filter for `reviews_due_total`. Uses `ix_cards_due`.
- **New lesson:** the first active lesson (order `topics.position, lessons.position, lessons.created_at, lessons.id`; `lessons.position` comes from #4, where API-created lessons get max + 1 in their topic) that `EXISTS` a card with `NOT EXISTS (review of that card with reviewed_at < :day_start)`. Its cards returned are those with `NOT EXISTS (any review)`, ordered `created_at, id`.

Why "new as of the day's start": a lesson started yesterday and finished today stays today's lesson (cards `[]`) instead of the next lesson appearing — one new lesson per day without a stored "today's lesson" row. The one way to see two in a day is adding content that sorts earlier after finishing today's lesson; acceptable for one user.

Cards of today's lesson that were already rated today are in state `learning` and show up under `reviews` when due before `day_end`; the client (#6) and the gate (#7) decide what "session done" means.

Response:

```json
{
  "date": "2026-12-01",
  "tz": "Europe/Vilnius",
  "day_start": "2026-11-30T22:00:00Z",
  "day_end": "2026-12-01T22:00:00Z",
  "reviews_due_total": 2,
  "reviews": [CardOut, ...],
  "new_lesson": {"lesson": LessonOut, "cards": [CardOut, ...]} | null
}
```

## 6. Configuration

`SESSION_MAX_REVIEWS` (int 1–200, default 20 when unset or empty) is read by `load_settings` into `Settings.session_max_reviews`; other values raise `ConfigError` naming the variable without its value. Compose passes `SESSION_MAX_REVIEWS: ${SESSION_MAX_REVIEWS:-20}` to `api`, and `.env.example` lists it (the SEC-02 "Example lists every variable" test enforces that). An env var, not a settings table: there is no settings API yet and the app has no admin screen for it; moving it into the app later is a small change.

## 7. Tests

| Seam | Where | Runs |
|---|---|---|
| `scheduler.review_card`, fixture | `tests/unit/test_fr02_scheduler.py`, `tests/unit/test_fr02_fsrs_fixture.py` | local + CI |
| py-fsrs oracle | `tests/oracle/test_fr02_fsrs_oracle.py` | CI |
| `days.day_window`, `load_settings` | `tests/unit/test_fr01_days.py`, `tests/unit/test_fr01_settings.py` | local + CI |
| schema checks | `tests/db/test_fr02_schema.py` | CI |
| `POST /reviews` | `tests/api/test_fr02_reviews.py` | CI |
| `GET /session/today` | `tests/api/test_fr01_session.py` (clock override; review history seeded through `POST /reviews` or `db_session`) | CI |

`tests/oracle/` has a `conftest.py`-free layout and imports `fsrs` directly; it is collected by `uv run pytest` in CI (`testpaths = ["tests"]`) but not by `python3 -m pytest tests/unit`.
