# Design: add-fsrs-scheduling

The daily session (`GET /session/today`, FR-01) is the follow-up change `add-daily-session` (backlog #3b), split off on the spec-reviewer's advice.

## 1. FSRS implementation: a stdlib port of py-fsrs 6.3.4, with py-fsrs as the CI oracle

**Options**

| | py-fsrs in production | Own stdlib port, py-fsrs as oracle (chosen) |
|---|---|---|
| Correctness | Reference code | Must match the reference, checked in CI on every push |
| Testable in the sandbox | No: no PyPI here, and downloaded code is not run locally | Yes: `python3 -m pytest tests/unit` |
| Shared fixture | Can be computed only in CI, then copied back by hand | Generated locally from the port, checked against py-fsrs in CI |
| Our state model | Needs a mapping layer anyway (py-fsrs 6 has no `New` state, no `reps`/`lapses`) | The mapping is part of the port |
| Kotlin port (#5) | Ported from py-fsrs source | Ported from ~150 lines we own, in the same shape |

ADR-0001 says "py-fsrs on the backend, a small Kotlin port in the app, both checked against one shared fixture". The chosen option keeps py-fsrs as the reference the other two are checked against, but runs our own port in production. ADR-0001 carries a dated amendment recording this (2026-12-01, orchestrator's decision; Edgar may revert — the oracle test makes both options behave the same, so reverting is a small change).

**Pinned reference:** `fsrs==6.3.4` (released 2026-11-29) in the `dev` dependency group only. Exact pin, not `~=`: the fixture is numeric, and the oracle test also asserts `importlib.metadata.version("fsrs") == fixture["fsrs_version"]`, so a version bump is a deliberate fixture regeneration. `backend/CLAUDE.md` records this as the one exception to the `~=` rule. The port rules below were checked against the 6.3.4 tag's `fsrs/scheduler.py` (`review_card`, `_short_term_stability`, `_next_interval`, `get_card_retrievability`).

**Scheduler settings** (py-fsrs `Scheduler` defaults except fuzzing):

- `parameters` = py-fsrs 6.3.4 `DEFAULT_PARAMETERS` (FSRS-6, 21 values): `0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542`
- `desired_retention` 0.9; `learning_steps` (1 min, 10 min); `relearning_steps` (10 min); `maximum_interval` 36500 days
- `enable_fuzzing = False`. Fuzz is random; with it the backend, the Kotlin port and the fixture could not agree. A single user does not need load spreading.

**Port rules** (what `learn_backend/scheduler.py` must reproduce; the Kotlin port in #5 follows the same list):

- `DECAY = -w[20]`, `FACTOR = 0.9 ** (1 / DECAY) - 1`; stability floor 0.001; difficulty clamped to [1, 10].
- Elapsed days = `(reviewed_at - last_review).days`, i.e. floor of whole 24-hour periods (Kotlin: `floorDiv(seconds, 86400)`). Under 1 day → short-term stability `S * e^(w17 (rating - 3 + w18)) * S^(-w19)`, where the growth factor is clamped to ≥ 1 for Hard, Good and Easy alike and left unclamped for Again (6.3.4 source); otherwise recall/forget stability with retrievability `(1 + FACTOR * max(0, days) / S) ** DECAY`. Recall (Hard/Good/Easy): `S * (1 + e^w8 * (11 - D) * S^(-w9) * (e^((1 - R) w10) - 1) * hard * easy)` with `hard = w15` for Hard else 1, `easy = w16` for Easy else 1. Forget (Again): `min(w11 * D^(-w12) * ((S + 1)^w13 - 1) * e^((1 - R) w14), S / e^(w17 * w18))` — the second (short-term) term is easy to miss. Every new stability (initial, short-term, recall, forget) is floored at 0.001. The same three-way choice (no stability yet → initial values; < 1 day → short-term; else long-term) applies in `learning`, `review` and `relearning`; difficulty is updated in the last two branches.
- Initial stability `w[rating-1]`; initial difficulty `w4 - e^(w5 (rating-1)) + 1` clamped; next difficulty = linear damping then mean reversion toward the unclamped initial Easy difficulty (`w7`), clamped.
- Next interval = `round(S / FACTOR * (0.9 ** (1/DECAY) - 1))` days, min 1, max 36500. Python's `round` is **round-half-even** (Kotlin: `Math.rint`).
- Learning/relearning (`steps` = learning steps (1 min, 10 min) for `learning`, relearning steps (10 min) for `relearning`), checked in this order:
  1. no steps configured, or `step ≥ len(steps)` and the rating is Hard/Good/Easy → graduate to `review`, step null, interval in days (the second case cannot arise with fixed steps, but the guard is kept; fixture kind `step-guard`);
  2. Again → step 0, interval `steps[0]`;
  3. Hard → step unchanged; interval keyed on the step **count**: `step == 0` and 1 step → `1.5 × steps[0]`; `step == 0` and ≥ 2 steps → `(steps[0] + steps[1]) / 2`; otherwise `steps[step]`. With our settings: learning step 0 → 5 min 30 s, learning step 1 → 10 min, relearning step 0 → 15 min;
  4. Good → if `step + 1 == len(steps)` graduate (as in 1), else step + 1 with interval `steps[step + 1]`;
  5. Easy → graduate.
- Review: Again → `relearning` step 0 with interval `relearning_steps[0]` when relearning steps are configured; with no relearning steps it stays `review`, step null, with a day interval. Hard/Good/Easy → stays `review`, day interval.
- `due = reviewed_at + interval`, `last_review = reviewed_at`, all in UTC. Graduation and review intervals are whole days (`timedelta(days=n)`); step intervals are the step durations. py-fsrs rejects a non-UTC `reviewed_at`; the port converts any aware time to UTC first (same instant, same result).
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

`reviewed_at` must be timezone-aware (any offset; converted to UTC). `review_card` raises `ValueError` for:

- a naive `reviewed_at`;
- a rating outside 1–4 (a `bool` is rejected too);
- an unknown `state`;
- a `review` or `relearning` card without stability or difficulty;
- a `learning` or `relearning` card without a step;
- a card with stability and difficulty but no `last_review` (retrievability needs it).

`raw_interval_days(S)` exposes the unrounded interval so the fixture can tag exact `.5` values (`half-even`).

## 2. Shared fixture `backend/tests/fixtures/fsrs_cases.json`

Produced by `backend/tests/fixtures/gen_fsrs_cases.py` (stdlib; imports `learn_backend.scheduler`; deterministic; `python3 tests/fixtures/gen_fsrs_cases.py > tests/fixtures/fsrs_cases.json` from `backend/` with `PYTHONPATH=src`). Committed. Checked in three places:

1. `tests/unit/test_fr02_fsrs_fixture.py` (local + CI): every case reproduces through `review_card` (exact state/step/due/last_review/reps/lapses, stability/difficulty within 1e-9); the coverage kinds below are present; regenerating in memory and parsing both gives the same cases (names, inputs and every field; floats within 1e-9, not `repr` bytes), so hand edits are caught but a last-bit float difference between Python builds is not a failure.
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

**Coverage kinds** (the unit test fails if one is missing): `new`, `learning`, `review`, `relearning` × `rating-1`…`rating-4`; `short-term` (< 1 day since last review) and `long-term`; `early` (review card reviewed ≥ 1 day before due); `overdue-100d`; `max-interval` (stability large enough to hit 36500); `step-guard` (a learning card whose step is past the configured steps); `half-even` (a graduation/review interval whose raw value is exactly `n.5` days, e.g. S = 4.5 → 4 days, which catches a round-half-up port). Cases come from (a) hand-built input cards and (b) chains: a new card reviewed through a fixed rating/gap sequence, each step emitted as one case, so states reached by real use are covered. About 70 cases.

## 3. Schema (Alembic revision `0003_fsrs_scheduling`)

Change #4 `add-seed-content` landed first with revision `0002` (`0002_seed_keys.py`: `lessons.position`, `seed_key`). This change's revision is `0003` (`0003_fsrs_scheduling.py`) with `down_revision = "0002"`.

| Table | Change |
|---|---|
| `cards` | add `step int null`; check `step IS NULL OR step >= 0`; check `(state IN ('learning','relearning')) = (step IS NOT NULL)` |
| `reviews` | add `too_fast boolean not null default false`; add `applied boolean not null default true` |

No existing row breaks the checks: before this change every card is `new` (no API wrote FSRS state). `downgrade()` drops the three columns and the checks; CI runs up → down → up as before. `models.py` mirrors it (the drift test compares them). `CardOut` gains `step`; FSRS fields stay unwritable through `/cards` (`extra="forbid"`), so the FR-04 delta only adds `step` to the list. `upgrade()` still sets `step = 0` on any `learning`/`relearning` card with a null step before adding the check, so a hand-edited database cannot block the migration. `downgrade()` loses the step of cards in learning/relearning and the `too_fast`/`applied` flags of stored reviews.

`too_fast` = `duration_ms < 3000` at the time of the review (constant `MIN_COUNTED_DURATION_MS = 3000` in `scheduler.py`). It is stored rather than recomputed so a later threshold change does not rewrite history. FR-07's other rule (multiple choice counts half) needs only the card type, which is already stored; the blocker change (#7) decides what counts.

`applied` is false only for a review stored as history without changing the card (§4 step 3). Session building (#3b) and the gate (#7) can then tell "Edgar answered this card at that time" (all rows) from "this row moved the schedule" (`applied` rows).

## 4. `POST /reviews`

Request (`extra="forbid"`):

| Field | Type | Rule |
|---|---|---|
| `id` | UUID | client-generated; idempotency key (offline sync in #5) |
| `card_id` | UUID | existing card, else 422 on `card_id` |
| `rating` | int | 1–4 |
| `reviewed_at` | datetime with offset (`AwareDatetime`) | ≥ 2020-01-01T00:00:00Z (fixed epoch, so old offline reviews stay valid) and ≤ server now + 5 min, else 422; earlier than the card's `last_review` → stored with `applied` false |
| `duration_ms` | int | 0–86 400 000 |
| `answer_mode` | `typed` \| `spoken` \| `choice` \| null | |
| `answer_text` | string ≤ 20 000, no NUL character \| null | stored as given (data, never instructions); NUL → 422 (Postgres `text` cannot hold it; card texts share the rule) |

Response: `{"review": ReviewOut, "card": CardOut}`; `ReviewOut` includes `too_fast` and `applied`. 201 when stored, 200 for an identical replay.

Flow in one transaction:

1. `SELECT … FROM reviews WHERE id = :id`. If found: same `card_id`, `rating`, `reviewed_at` (same instant), `duration_ms`, `answer_mode`, `answer_text` → 200 with the stored review and the card as it is now; anything different → 409 `{"detail": {"code": "id_conflict"}}`. Nothing changes.
2. `SELECT … FROM cards WHERE id = :card_id FOR UPDATE` (serialises two reviews of one card). Missing → 422.
3. `reviewed_at < card.last_review` → insert the review with `applied = false` and `too_fast`, leave the card untouched, commit, 201. Re-running FSRS over a reordered history would rewrite state the phone already showed; one user with a phone and maybe a second device loses nothing by keeping the late answer as history only.
4. Otherwise `review_card(...)`, write the new state to the card, insert the review with `applied = true` and `too_fast`, commit, 201.
5. A primary-key clash at commit (the same `id` sent twice at once by two requests) → roll back and go to step 1, once. **Note for the code reviewer:** this retry is the only path where two identical concurrent requests both reach the insert; test it by inserting the review row through `db_session` between the lookup and the commit (or by calling the route's service function twice on one id) rather than with threads.

**Notes for the sync client (#5):** 201 and 200 both mean "accepted, drop it from the queue". 409 `id_conflict` means a client bug (an id reused for different content): log it and drop it. 422 is final — a `reviewed_at` more than 5 min in the future (fix the device clock first), a deleted card (`card_id` unknown) or an invalid body will never succeed on retry, so it must not be retried; keep it in a dead-letter list for inspection. 401 and network errors are retried.

Reviews are accepted for cards in any lesson status: an offline review of a card whose lesson was archived meanwhile must not be lost.

The server's "now" comes from `learn_backend.clock.get_now` (a FastAPI dependency returning `datetime.now(UTC)`), overridden in API tests. `add-daily-session` reuses it.

## 5. Tests

| Seam | Where | Runs |
|---|---|---|
| `scheduler.review_card`, fixture | `tests/unit/test_fr02_scheduler.py`, `tests/unit/test_fr02_fsrs_fixture.py` | local + CI |
| py-fsrs oracle | `tests/oracle/test_fr02_fsrs_oracle.py` | CI |
| schema checks | `tests/db/test_fr04_step_schema.py` (step/state check), `tests/db/test_fr02_review_flags.py` (`too_fast`, `applied` defaults) | CI |
| `POST /reviews` | `tests/api/test_fr02_reviews.py` | CI |

`tests/oracle/` has a `conftest.py`-free layout and imports `fsrs` directly; it is collected by `uv run pytest` in CI (`testpaths = ["tests"]`) but not by `python3 -m pytest tests/unit`.
