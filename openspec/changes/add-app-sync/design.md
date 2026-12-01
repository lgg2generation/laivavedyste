# Design: add-app-sync

Builds on `add-fsrs-scheduling` (#3: `POST /reviews`, port rules in its `design.md` §1, client-queue notes in §4, `fsrs_cases.json`) and `add-daily-session` (#3b: `GET /session/today`, the session rule in its `design.md` §2–§3).

## 1. Module layout

```
learnApp/src/
  commonMain/kotlin/lt/ekdev/learnunlock/
    domain/fsrs/Fsrs.kt              FsrsCard, Fsrs.reviewCard, constants (pure)
    domain/session/SessionBuilder.kt SessionSnapshot -> Session (pure, FR-01 rule)
    domain/settings/BackendSettings.kt  URL/token validation, Credentials (redacted toString)
    domain/sync/SyncStatus.kt        SyncStatus, syncStatusLines(status) -> List<String>
    data/local/LocalStore.kt         repository over LearnDatabase
    data/local/DriverFactory.kt      expect class DriverFactory { fun create(): SqlDriver }
    data/remote/Dto.kt  LearnApi.kt  Ktor client, kotlinx.serialization DTOs
    data/settings/CredentialStore.kt interface CredentialStore; expect class PlatformCredentialStore
    sync/SyncEngine.kt               push queue, pull, status StateFlow
    ui/SettingsScreen.kt  ui/SyncStatusCard.kt
  commonMain/sqldelight/lt/ekdev/learnunlock/db/*.sq
  commonTest/kotlin/...              + generated FSRS_CASES_JSON (see §7)
  androidUnitTest/kotlin/.../InMemoryDriver.android.kt   actual fun inMemoryDriver() (JdbcSqliteDriver)
  iosTest/kotlin/.../InMemoryDriver.ios.kt               actual fun inMemoryDriver() (native in-memory)
  androidMain/   DriverFactory (AndroidSqliteDriver), PlatformCredentialStore (Keystore), network_security_config.xml
  iosMain/       DriverFactory (NativeSqliteDriver), PlatformCredentialStore (in-memory)
```

Decisions stay in plain Kotlin (`domain/`, `LocalStore`, `SyncEngine`) and are tested in `commonTest`; Android code only builds the driver, the credential store and the HTTP engine and passes them to `App(deps)`. `expect`/`actual` classes need `-Xexpect-actual-classes` in `compilerOptions` (Beta in Kotlin 2.0) to keep the build free of that warning.

## 2. Local store (SQLDelight, database `LearnDatabase`, schema version 1)

Times the app compares (`due`, `last_review`, `reviewed_at`) are `INTEGER` epoch milliseconds; server timestamps that only order rows or act as cursors (`created_at`, `updated_at`) are kept as the ISO text the server sent and parsed to `Instant` (microseconds kept) when used. Ids are the server's lowercase canonical UUID strings, so Kotlin string order equals Postgres `uuid` order (byte-wise) for the `id` tie-breakers.

| Table | Columns |
|---|---|
| `topic` | `id` PK, `slug`, `name`, `kind`, `position`, `created_at`, `updated_at` |
| `lesson` | `id` PK, `topic_id`, `type`, `title`, `body_md`, `media_url`, `video_start_s`, `video_end_s`, `source_url`, `status`, `position`, `created_at`, `updated_at` |
| `card` | `id` PK, `lesson_id`, `type`, `prompt`, `answer`, `explanation`, `options_json`, `stability` REAL, `difficulty` REAL, `due`, `state`, `step`, `reps`, `lapses`, `last_review`, `created_at`, `updated_at` |
| `review` | `id` PK, `card_id` (no FK: a queued review may outlive its card), `rating`, `reviewed_at`, `duration_ms`, `answer_mode`, `answer_text`, `applied`, `too_fast`, `created_at` (server, null while queued), `sync_state` (`queued` \| `synced` \| `rejected`), `local_seq` (null for pulled rows), `reject_reason` (`"<status> <code>"`, e.g. `"409 id_conflict"`) |
| `meta` | `key` PK, `value` — `reviews_cursor`, `session_max_reviews`, `server_session` (date + `reviews_due_total`), `last_sync_at`, `last_sync_error` |

Index `review(sync_state, local_seq)` and `review(card_id, reviewed_at)`; `card(due)`.

`LocalStore` (all `suspend`, on an injected dispatcher; tests use the test dispatcher):

- `recordReview(cardId, rating, reviewedAt, durationMs, answerMode, answerText): ReviewId` — one transaction: a new random v4 UUID (`kotlin.uuid.Uuid.random()` is experimental in Kotlin 2.0.21, so a small `randomUuidV4()` helper formats 16 bytes from `kotlin.random.Random.Default`, lowercase), `reviewed_at` truncated to whole milliseconds (so a replayed body is byte-identical), `too_fast = durationMs < 3000`, `local_seq = max + 1`, `sync_state = queued`. If `reviewedAt < card.last_review` the row gets `applied = false` and the card is left alone (mirrors #3 §4 step 3); otherwise `Fsrs.reviewCard` updates the card and `applied = true`. Unknown card → `IllegalArgumentException`.
- `queued(): List<QueuedReview>` in `local_seq` order; `markSynced(id, serverReview, serverCard)`; `markRejected(id, reason)`.
- `applyServerCard(card)` — **server wins, then replay**: write the server's FSRS state, then re-apply this card's still-`queued` reviews (in `local_seq` order) through `Fsrs.reviewCard` with the same history rule. Because the scheduler is deterministic, the result is what the server will compute once those reviews arrive, and the phone never shows a card "going back" when a sync stops halfway.
- `replaceContent(topics, lessons, cards, reviews, cursor, maxReviews, serverSession)` — one transaction: delete and re-insert topics, lessons and cards; upsert pulled reviews by `id` (server values win, `sync_state = synced`); then replay queued reviews over every card that has any. Queued or rejected reviews of a card that vanished stay in `review` and are ignored by the session builder.
- `snapshot(): SessionSnapshot` and `sessionMaxReviews(): Int` (20 until a pull stored one).
- `status(): StoredStatus` — queued and rejected counts, last sync time and error, server session.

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
- Reviews considered: every `review` row with `sync_state` `synced` or `queued` (rejected ones never reached the server, so the server does not count them). Pulled rows include other devices' answers, which is why `GET /reviews` exists (§5).
- New lesson, due reviews, `reviews_done_today`, the "again after the cap" rule and the orderings are the same expressions as #3b §3, with ties broken by `id` string order (§2).
- `Session(date, dayStart, dayEnd, reviews: List<CardId>, reviewsDueTotal, reviewsDoneToday, newLesson: (LessonId, List<CardId>)?)`.

`maxReviews` comes from `LocalStore.sessionMaxReviews()`: the `max_reviews` of the last successful `GET /session/today`, 20 before the first sync.

## 5. Backend additions and pull strategy

**Review limit on the phone — a field in the session response.** `GET /session/today` gains `"max_reviews": <Settings.session_max_reviews>`. Chosen over a `GET /settings` route: the phone calls the session endpoint on every pull anyway, it is one field with no new route or auth surface, and the same response gives the server's `reviews_due_total` for the home screen's parity line (the server's count next to the device's).

**Reviews: `GET /reviews?since=&limit=`** (new route in `api/reviews.py`, same router as `POST /reviews`). `since` optional `AwareDatetime` (naive → 422 on `since`), `limit` 1–1000 (default 1000, else 422 on `limit`). Returns `list[ReviewOut]` with `created_at >= since`, ordered `created_at, id`, at most `limit`. `ReviewOut` gains `created_at` if #3 did not include it. `ix_reviews_created_at` (Alembic revision after #3's `0003`, `down_revision` re-pointed if needed) keeps it cheap.

The phone pages with an inclusive cursor: next `since` = last row's `created_at`; it stops when a page has fewer than `limit` rows. A full page whose last `created_at` equals the `since` it was asked with cannot advance; the sync stops with error `cursor_stuck` rather than loop (each `POST /reviews` is its own transaction, so more than 1000 rows sharing one `created_at` does not happen in practice). The stored cursor after a pull is `max(created_at) − 5 minutes`: Postgres `now()` is the transaction start, so a review whose transaction began before but committed after the previous pull would otherwise be skipped. Re-fetched rows upsert by `id`. Saving settings with a different backend URL clears the cursor.

**Content: full pull.** `GET /topics`, `GET /lessons` (all statuses), `GET /cards`. The backend has `updated_at` but no filter and no record of deletions, so an incremental pull would need a backend change (since-filters plus tombstones) larger than this one. For one user with hundreds of lessons the full pull is a few MB at most, and it runs only on app start, "Sync now" and saving settings — the after-review trigger pushes only. Incremental pull is out of scope; revisit if the pull gets slow.

**All-or-nothing.** Every pull request completes before `replaceContent` runs in one transaction; any failure leaves the store as it was.

## 6. Sync engine (`sync/SyncEngine.kt`)

`SyncEngine(store, api, credentials, clock, zone, scope)`; `suspend fun sync(pull: Boolean = true): SyncResult`; `fun requestSync(pull: Boolean)` launches `sync` in the injected scope (the app's, never `GlobalScope`); `status: StateFlow<SyncStatus>`. A `Mutex` makes syncs run one at a time; a request arriving while one runs waits and then runs, finding an empty queue.

1. **No credentials** → `NotConfigured`, no request.
2. **Push** each queued review in `local_seq` order, one `POST /reviews` with the stored fields:

   | Response | Action | Continue? |
   |---|---|---|
   | 201, 200 | `markSynced` with the returned review; `applyServerCard(card)` (server wins + replay) | yes |
   | 409 (`id_conflict`), 422, other 4xx except 401/408/429 | `markRejected("<status> <detail.code or field>")`; never sent again | yes |
   | 401 | stop, result `Unauthorized`, no pull | no |
   | 408, 429, 5xx, timeout, network error | stop, result `Offline` / `ServerError`; the review stays queued, order kept | no |

   A rejected review's local effect on its card disappears at the next pull (server state wins); rejected rows stay visible as a count on the home screen for inspection.
3. **Pull** (if `pull` and the push completed): §5, then `GET /session/today?tz=<zone.id>` for `max_reviews` and the server's counts. Store everything with `replaceContent`.
4. Record `last_sync_at` (on success) or `last_sync_error` (a kind: `offline`, `unauthorized`, `server_error`, `cursor_stuck`, `bad_response`) and publish the status.

**Conflicts in one line:** after a sync the server's card state wins; local queued reviews are replayed on top in recorded order; a queued review older than the card's last review (server or local) is history only, on both sides.

**Triggers:** app start (`LaunchedEffect` in `App`, pull), after `recordReview` (push only — #6 calls `requestSync(pull = false)`), "Sync now" (pull), saving settings (pull). No WorkManager: the gate makes Edgar open the app daily, which syncs; a background job can come with #7 if the gate needs it.

**Client config:** `HttpTimeout` (connect 10 s, request 30 s); `ContentNegotiation` JSON with `ignoreUnknownKeys = true` (backend additions must not break the phone) and `explicitNulls = false`; `Authorization: Bearer <token>` added per request from `CredentialStore.load()`; no Ktor `Logging` plugin. Errors map to the kinds above; exception messages are never shown or stored (they can carry the URL; the token is only ever in the header).

## 7. Shared FSRS fixture in `commonTest`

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

**Session parity.** There is no shared session fixture: the backend's session rule is SQL and a generator would need a database. The Kotlin tests port FR-01's scenarios with the same data instead, and the home screen shows the server's and the device's due counts side by side for a manual check. A shared fixture can follow if the two drift.

## 8. Versions (Kotlin 2.0.21, Compose MP 1.7.0, AGP 8.5.2)

| Library | Version | Note |
|---|---|---|
| SQLDelight (plugin, `android-driver`, `native-driver`, `sqlite-driver` for JVM tests) | 2.0.2 | Current 2.0.x; used with Kotlin 2.0.x in KMP projects |
| Ktor (`client-core`, `-content-negotiation`, `serialization-kotlinx-json`, `-okhttp`, `-darwin`, `-mock`) | 3.0.1 | Built with Kotlin 2.0.21 |
| kotlinx-coroutines (`core`, `android`, `test`) | 1.9.0 | Required by Ktor 3.0.1 |
| kotlinx-serialization-json | 1.7.3 | Already in the catalog; serialization plugin already declared at root |
| kotlinx-datetime | 0.6.1 | Already used |

New catalog entries only; Laivavedys's are not changed. The SQLDelight plugin is applied in `learnApp` only. These are chosen from known compatibility; **task 1's CI run confirms them** — if resolution or compilation fails, fall back to Ktor 2.3.12 (same client, `MockEngine` and content-negotiation API for what is used here) and record it under "Changes during implementation".

## 9. Backend URL and device token

- **Entered once** in the settings screen (URL field, token field with `PasswordVisualTransformation`, Save). `BackendSettings.validate(url, token)` returns field errors:
  - URL: `https://<host>[:port]` for any host, or `http://<host>[:port]` only when the host ends in `.ts.net` (Tailscale MagicDNS; WireGuard already encrypts that path). No user info, path other than `/`, query or fragment; a trailing `/` is dropped.
  - Token: 20–512 characters of `[A-Za-z0-9_-]` (what `secrets.token_urlsafe` produces), so it is always a valid header value.
- **Android cleartext:** `res/xml/network_security_config.xml` keeps cleartext off by default and permits it for `ts.net` with `includeSubdomains`. A raw `100.x.y.z` URL is rejected by validation (an IP range cannot be allowed in that file).
- **Storage:** `interface CredentialStore { load(): Credentials?; save(Credentials); clear() }` in `commonMain`, implemented by `expect class PlatformCredentialStore : CredentialStore`.
  - Android `actual` (constructor takes `Context`): an AES-256-GCM key in the Android Keystore (alias `learnunlock_token`, non-exportable); the encrypted token and IV, and the plain URL, in private `SharedPreferences`. `allowBackup="false"` is already set. Chosen over `EncryptedSharedPreferences` because androidx `security-crypto` is deprecated, and over DataStore because nothing here needs a Flow. ~50 lines, no new dependency.
  - iOS `actual`: in-memory only (not persisted) until iOS ships; Keychain then.
- **Never logged or shown:** `Credentials.toString()` prints `Credentials(url=…, token=***)`; no HTTP logging; status and error kinds carry no exception text; the settings screen never pre-fills the token (an empty token field on Save keeps the stored one).
- Android code here is thin and not unit-tested (Keystore needs a device); its behaviour is checked by installing the CI APK.

## 10. Home screen status

`syncStatusLines(status): List<String>` (pure, from `Strings`): "Not set up — open Settings" or "Last sync: <local time>"; "Waiting to sync: N"; "Not accepted: N" (only when > 0); the last error kind as a sentence; "On this phone: N reviews, new lesson: <title or none>"; "Server: N reviews due" (from the last pull). Labels are `Strings` entries (`syncNotConfigured`, `syncLastSync`, `syncQueued`, `syncRejected`, `syncErrorOffline`, `syncErrorUnauthorized`, `syncErrorServer`, `syncErrorCursorStuck`, `syncErrorBadResponse`, `syncOnPhone`, `syncServer`, `syncNow`, `settingsTitle`, `settingsUrl`, `settingsToken`, `settingsSave`, …); numbers and times are separate list items or appended outside the `Strings` constant, so no string template sits in a `Text(...)` call. The card has "Sync now" and "Settings" buttons (≥ 48 dp). Navigation is a `remember`ed screen enum in `App`; no navigation library.

## 11. Tests

| Seam | Where | Runs |
|---|---|---|
| `Fsrs.reviewCard`, fixture | `commonTest/.../domain/fsrs/FsrsTest.kt`, `FsrsFixtureTest.kt` | CI `Learn app APK` |
| `LocalStore` | `commonTest/.../data/local/LocalStoreTest.kt` (in-memory driver) | CI |
| `SessionBuilder` | `commonTest/.../domain/session/SessionBuilderTest.kt` | CI |
| `LearnApi`, `SyncEngine` | `commonTest/.../data/remote/LearnApiTest.kt`, `sync/SyncEngineTest.kt` (MockEngine, `runTest`) | CI |
| `BackendSettings`, `syncStatusLines`, `Strings` | `commonTest/.../domain/...`, existing `StringsTest` | CI |
| `GET /reviews`, `max_reviews` | `backend/tests/api/test_fr10_reviews_list.py`, `test_fr01_session.py` | CI `Backend tests` |
