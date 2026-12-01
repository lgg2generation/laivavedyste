# Design: add-app-store

Builds on `add-fsrs-scheduling` (#3: port rules in its `design.md` §1, `POST /reviews` semantics in §4, `fsrs_cases.json` in §2) and `add-daily-session` (#3b: the session rule in its `design.md` §2–§3). The network side is `add-app-sync` (#5b), which calls the store functions defined here.

## 1. Module layout

```
learnApp/src/
  commonMain/kotlin/lt/ekdev/learnunlock/
    domain/fsrs/Fsrs.kt              FsrsCard, Fsrs.reviewCard, constants (pure)
    domain/session/SessionBuilder.kt SessionSnapshot -> Session (pure, FR-01 rule)
    data/local/LocalStore.kt         repository over LearnDatabase
    data/local/DriverFactory.kt      expect class DriverFactory { fun create(): SqlDriver }
    data/local/Uuid.kt               randomUuidV4()
  commonMain/sqldelight/lt/ekdev/learnunlock/db/*.sq
  commonTest/kotlin/...              + generated FSRS_CASES_JSON (§5)
  androidUnitTest/kotlin/.../InMemoryDriver.android.kt   actual fun inMemoryDriver() (JdbcSqliteDriver.IN_MEMORY + Schema.create)
  iosTest/kotlin/.../InMemoryDriver.ios.kt               actual fun inMemoryDriver() (native in-memory driver)
  androidMain/   actual class DriverFactory(context) (AndroidSqliteDriver, "learn.db")
  iosMain/       actual class DriverFactory() (NativeSqliteDriver, "learn.db")
```

Decisions stay in plain Kotlin (`domain/`, `LocalStore`) and are tested in `commonTest`. Nothing constructs `DriverFactory` yet: #5b wires the store into `App` with the network client. `expect`/`actual` classes need `-Xexpect-actual-classes` in `compilerOptions` (Beta in Kotlin 2.0) to keep the build free of that warning.

## 2. Local store (SQLDelight, database `LearnDatabase`, schema version 1)

Times the app compares (`due`, `last_review`, `reviewed_at`) are `INTEGER` epoch milliseconds; server timestamps that only order rows or act as cursors (`created_at`, `updated_at`) are kept as the ISO text the server sent and parsed to `Instant` (microseconds kept) when used. Ids are the server's lowercase canonical UUID strings, so Kotlin string order equals Postgres `uuid` order (byte-wise) for the `id` tie-breakers. Precision: the server keeps microseconds; the phone keeps `due`, `last_review` and `reviewed_at` in whole milliseconds. Every review time the app produces is whole milliseconds already, so FSRS results agree; a server `due` with sub-millisecond digits (none is produced today) would be truncated, which can only move a card's due earlier by < 1 ms.

| Table | Columns |
|---|---|
| `topic` | `id` PK, `slug`, `name`, `kind`, `position`, `created_at`, `updated_at` |
| `lesson` | `id` PK, `topic_id`, `type`, `title`, `body_md`, `media_url`, `video_start_s`, `video_end_s`, `source_url`, `status`, `position`, `created_at`, `updated_at` |
| `card` | `id` PK, `lesson_id`, `type`, `prompt`, `answer`, `explanation`, `options_json`, `stability` REAL, `difficulty` REAL, `due`, `state`, `step`, `reps`, `lapses`, `last_review`, `created_at`, `updated_at` |
| `review` | `id` PK, `card_id` (no FK: a queued review may outlive its card), `rating`, `reviewed_at`, `duration_ms`, `answer_mode`, `answer_text`, `applied`, `too_fast`, `created_at` (server, null while queued), `sync_state` (`queued` \| `synced` \| `rejected`), `local_seq` (null for pulled rows), `reject_reason` (`"<status> <code>"`, e.g. `"409 id_conflict"`) |
| `meta` | `key` PK, `value` — `session_max_reviews` here; #5b adds its own keys (review cursor, last sync time and error, server session counts) without a schema change |

Index `review(sync_state, local_seq)` and `review(card_id, reviewed_at)`; `card(due)`.

`LocalStore` (all `suspend`, on an injected dispatcher; tests use the test dispatcher):

- `recordReview(cardId, rating, reviewedAt, durationMs, answerMode, answerText): ReviewId` — one transaction: a new random v4 UUID (`kotlin.uuid.Uuid.random()` is experimental in Kotlin 2.0.21, so a small `randomUuidV4()` helper formats 16 bytes from `kotlin.random.Random.Default`, lowercase), `reviewed_at` truncated to whole milliseconds (so a replayed body is byte-identical), `too_fast = durationMs < 3000`, `local_seq = max + 1`, `sync_state = queued`. If `reviewedAt < card.last_review` the row gets `applied = false` and the card is left alone (mirrors `add-fsrs-scheduling` `design.md` §4 step 3); otherwise `Fsrs.reviewCard` updates the card and `applied = true`. Unknown card → `IllegalArgumentException`.
- `queued(): List<StoredReview>` in `local_seq` order; `markSynced(serverReview)` (the row `serverReview.id`, only while it is `queued`: sync state `synced`, the server's `applied`, `too_fast`, `created_at`; the card is not touched; a rejected row is settled only by a pull, below); `markRejected(id, reason)` (only a `queued` row).
- **Rejected reviews and the card.** `recordReview` schedules the card at once, so a review the backend later rejects has already changed the local card. The store does not undo it: #5b's sync engine pulls content (`replaceContent`) after any rejection, and the server state replaces the card, replaying only still-queued reviews (orchestrator decision from #5's code review).
- `applyServerCard(card)` — **server wins, then replay** (the only function besides `recordReview` and `replaceContent` that writes a card): write the server's FSRS state, then re-apply this card's still-`queued` reviews (in `local_seq` order) through `Fsrs.reviewCard` with the same history rule: a queued review older than the card's `last_review` after the server state is applied leaves the card unchanged and its row gets `applied = false`. Because the scheduler is deterministic, the result is what the server will compute once those reviews arrive, and the phone never shows a card "going back" when a sync stops halfway.
- `replaceContent(topics, lessons, cards, reviewRows, maxReviews: Int?, extraMeta: Map<String, String> = emptyMap())` — one transaction (a null `maxReviews` keeps the stored limit; the `extraMeta` entries let #5b store its cursor in the same transaction): delete and re-insert topics, lessons and cards; upsert pulled reviews by `id` (server values win, `sync_state = synced`, `local_seq` and `reject_reason` cleared — so a pulled row whose id matches a local `queued` or `rejected` row settles it: the backend has that review, e.g. after a 409 `id_conflict` or a response lost on the way back); then replay queued reviews over every card that has any. Queued or rejected reviews of a card that vanished stay in `review` and are ignored by the session builder. Duplicate ids in pulled content are an error: topics, lessons and cards go in with plain `INSERT` (a repeated id fails the transaction and the store stays as it was), and repeated review ids are rejected with `IllegalArgumentException` before anything is written.
- `snapshot(): SessionSnapshot` and `sessionMaxReviews(): Int` (20 until `replaceContent` stored one).
- `status(): StoredStatus` — queued and rejected counts (#5b adds the sync fields).

The `markSynced`, `applyServerCard` and `replaceContent` callers arrive with #5b's sync engine; here they are tested directly at the store level, so their rules are fixed before any network code exists.

The schema is created by `LearnDatabase.Schema` (version 1). Later changes add `.sqm` migrations.

## 3. FSRS port (`domain/fsrs/Fsrs.kt`)

Implements every port rule in `add-fsrs-scheduling` `design.md` §1, same parameters, steps and our `new`/`reps`/`lapses` additions. Kotlin specifics:

- `kotlin.math.round` is round-half-even, like Python's `round` (no `Math.rint` needed; works on every target).
- Elapsed days: `(reviewedAt - lastReview).inWholeMilliseconds.floorDiv(86_400_000L)` — floor like Python's `timedelta.days`, also for negative durations.
- `pow`/`exp` from `kotlin.math`; JVM and CPython libm may differ in the last bit, so stability/difficulty are compared within 1e-9 (as the backend's own fixture test does). Interval rounding could flip on such a bit only at an exact .5, which the fixture inputs avoid.
- `FsrsCard(state, step, stability, difficulty, due: Instant, lastReview: Instant?, reps, lapses)`; `reviewCard` throws `IllegalArgumentException` for a rating outside 1–4.
- Constants exposed for the fixture test: `PARAMETERS`, `DESIRED_RETENTION`, `LEARNING_STEPS`, `RELEARNING_STEPS`, `MAXIMUM_INTERVAL_DAYS`, `REFERENCE_VERSION = "6.3.4"`.

## 4. On-device session (`domain/session/SessionBuilder.kt`)

`build(snapshot, now, zone, maxReviews): Session` reproduces #3b `design.md` §2–§3 over in-memory lists:

- Day window: `date = now.toLocalDateTime(zone).date`, `dayStart = date.atStartOfDayIn(zone)`, `dayEnd = date.plus(1, DAY).atStartOfDayIn(zone)`. Equals the backend's `zoneinfo` result for every zone without a DST jump at midnight (none Edgar uses; #3b already accepts this).
- Reviews considered: every `review` row with `sync_state` `synced` or `queued` (rejected ones never reached the server, so the server does not count them). Rows pulled by #5b include other devices' answers (#5b adds `GET /reviews` for that).
- New lesson, due reviews, `reviews_done_today`, the "again after the cap" rule and the orderings are the same expressions as #3b §3, with ties broken by `id` string order (§2).
- `Session(date, dayStart, dayEnd, reviews: List<CardId>, reviewsDueTotal, reviewsDoneToday, newLesson: (LessonId, List<CardId>)?)`.

`maxReviews` comes from `LocalStore.sessionMaxReviews()`: 20 until a value is stored. #5b stores the backend's `SESSION_MAX_REVIEWS` there on every pull (a `max_reviews` field it adds to `GET /session/today`).

## 5. Shared FSRS fixture in `commonTest`

A Gradle task in `learnApp/build.gradle.kts`, `generateFsrsFixture`, reads `rootProject.file("backend/tests/fixtures/fsrs_cases.json")` (declared as an `@InputFile`, so a fixture change reruns the tests) and writes `build/generated/fsrsFixture/kotlin/lt/ekdev/learnunlock/fixtures/FsrsFixture.kt`:

```kotlin
internal val FSRS_CASES_JSON: String = buildString {
    append("{\"fsrs_version\": \"6.3.4\", ...")   // escaped chunks of ≤ 8000 chars
    append("...")
}
```

Escaping `\`, `"`, `$`, `\n`, `\r`, `\t`; chunks keep each literal far below the JVM's 65 535-byte constant limit. `kotlin.sourceSets.commonTest.kotlin.srcDir(generateFsrsFixture.map { it.outputDir })` wires the dependency. A missing file fails the task with a message naming the path.

Why not read the file by relative path at test time: common code has no file API, the JVM working directory differs between Gradle and the IDE, and the iOS test target could not read it. Why not a committed copy: two copies drift. Generated code keeps one source of truth and works on every target.

The test parses it with `kotlinx.serialization.json.Json.parseToJsonElement` and checks: `fsrs_version == Fsrs.REFERENCE_VERSION`; parameters, retention, steps and max interval equal Kotlin's; at least one case for every coverage kind listed in #3 `design.md` §2 (so an empty or truncated file fails); every case reproduces.

**Session parity.** There is no shared session fixture: the backend's session rule is SQL and a generator would need a database. The Kotlin tests port FR-01's scenarios with the same data instead, and #5b's home status card shows the server's and the device's due counts side by side for a manual check on the phone. A shared fixture can follow if the two drift.

## 6. Versions (Kotlin 2.0.21, Compose MP 1.7.0, AGP 8.5.2)

| Library | Version | Note |
|---|---|---|
| SQLDelight (plugin, `android-driver`, `native-driver`, `sqlite-driver` for JVM tests) | 2.0.2 | Current 2.0.x; used with Kotlin 2.0.x in KMP projects |
| kotlinx-coroutines (`core`, `test`) | 1.9.0 | Also what Ktor 3.0.1 needs in #5b |
| kotlinx-serialization-json | 1.7.3 | Already in the catalog; the serialization plugin is already declared at the root |
| kotlinx-datetime | 0.6.1 | Already used |

New catalog entries only; Laivavedys's are not changed. The SQLDelight plugin is applied in `learnApp` only. These are chosen from known compatibility; **task 1's CI run confirms them** — if SQLDelight 2.0.2 does not resolve or compile, record the working version under "Changes during implementation".

## 7. Tests

| Seam | Where | Runs |
|---|---|---|
| `Fsrs.reviewCard`, fixture | `commonTest/.../domain/fsrs/FsrsTest.kt`, `FsrsFixtureTest.kt` | CI `Learn app APK` |
| `LocalStore` | `commonTest/.../data/local/LocalStoreTest.kt` (in-memory driver) | CI |
| `SessionBuilder` | `commonTest/.../domain/session/SessionBuilderTest.kt` | CI |
