# Design: add-app-sync

Builds on `add-app-store` (#5: `LocalStore`, `Fsrs`, `SessionBuilder`, `DriverFactory`), `add-fsrs-scheduling` (#3: `POST /reviews` and its client notes in `design.md` §4) and `add-daily-session` (#3b: `GET /session/today`, `Settings.session_max_reviews`).

## 1. Module layout (added to #5's)

```
learnApp/src/
  commonMain/kotlin/lt/ekdev/learnunlock/
    domain/settings/BackendSettings.kt  URL/token validation, Credentials (redacted toString)
    domain/sync/SyncStatus.kt        SyncStatus, syncStatusLines(status, zone) -> List<String>
    data/remote/Dto.kt  LearnApi.kt  Ktor client, kotlinx.serialization DTOs
    data/settings/CredentialStore.kt interface CredentialStore; expect class PlatformCredentialStore
    sync/SyncEngine.kt               push queue, pull, status StateFlow
    ui/SettingsScreen.kt  ui/SyncStatusCard.kt
    App.kt                           App(deps: AppDependencies)
  androidMain/   PlatformCredentialStore (Keystore), res/xml/network_security_config.xml, MainActivity builds deps
  iosMain/       PlatformCredentialStore (in-memory), MainViewController builds deps
backend/src/learn_backend/   api/reviews.py (GET), sessions schema (max_reviews), schemas.ReviewOut.created_at
```

Decisions stay in plain Kotlin and are tested in `commonTest`; Android code only builds the driver (#5's `DriverFactory`), the credential store and the OkHttp engine and passes them to `App(deps)`.

## 2. Backend additions and pull strategy

**Review limit on the phone — a field in the session response.** `GET /session/today` gains `"max_reviews": <Settings.session_max_reviews>`. It is specified under FR-19 (the sync needs it) rather than as a second MODIFIED FR-01, so FR-01's text (as #5 leaves it) needs no second full-text rewrite; FR-19 names the field and its endpoint. Chosen over a `GET /settings` route: the phone calls the session endpoint on every pull anyway, it is one field with no new route or auth surface, and the same response gives the server's `reviews_due_total` for the home screen's parity line (the server's count next to the device's).

**Reviews: `GET /reviews?since=&limit=`** (new route in `api/reviews.py`, same router as `POST /reviews`). `since` optional `AwareDatetime` (naive → 422 on `since`), `limit` 1–1000 (default 1000, else 422 on `limit`). Returns `list[ReviewOut]` with `created_at >= since`, each row with exactly `id`, `card_id`, `rating`, `reviewed_at`, `duration_ms`, `answer_mode`, `answer_text`, `created_at`, `applied`, `too_fast` (the columns #5's local `review` table stores; `llm_grade` is not exposed), ordered `created_at, id`, at most `limit`. `ReviewOut` gains `created_at`: #3 specifies `ReviewOut` with `too_fast` and `applied` but not `created_at`, so this change adds it (also returned by `POST /reviews`, which is additive). `ix_reviews_created_at` (an Alembic revision after #3b's head — #3b adds none, so `down_revision` is #3's `0003`; re-point it at the actual head when rebasing) keeps it cheap.

The phone pages with an inclusive cursor and `limit` = the engine's page size (`SyncEngine(reviewPageSize = 1000)`, a constructor parameter so tests use 2): next `since` = last row's `created_at`; it stops when a page has fewer rows than the page size. A full page whose last `created_at` equals the `since` it was asked with cannot advance; the sync stops with error `cursor_stuck` rather than loop (each `POST /reviews` is its own transaction, so more than 1000 rows sharing one `created_at` does not happen in practice). The stored cursor after a pull is `max(created_at) − 5 minutes`: Postgres `now()` is the transaction start, so a review whose transaction began before but committed after the previous pull would otherwise be skipped. Re-fetched rows upsert by `id`. `SyncEngine.saveSettings` clears the cursor when the URL differs from the stored one (§5). A pulled row whose `id` matches a local `queued` or `rejected` row settles it as synced (#5's `replaceContent` rule) — e.g. after a 409 `id_conflict`, the backend's version of that review replaces the phone's.

**Content: full pull.** `GET /topics`, `GET /lessons` (all statuses), `GET /cards`. The backend has `updated_at` but no filter and no record of deletions, so an incremental pull would need a backend change (since-filters plus tombstones) larger than this one. For one user with hundreds of lessons the full pull is a few MB at most, and it runs only on app start, "Sync now" and saving settings — the after-review trigger pushes only. Incremental pull is out of scope; revisit if the pull gets slow.

**All-or-nothing.** Every pull request completes before `replaceContent` runs in one transaction; any failure leaves the store as it was.

## 3. Sync engine (`sync/SyncEngine.kt`)

`SyncEngine(store, api, credentials, clock, zone, scope, reviewPageSize = 1000)`; `suspend fun sync(pull: Boolean = true): SyncResult` (with `pull = false` it makes no GET request); `suspend fun saveSettings(url, tokenInput): SettingsResult` (validates, keeps the stored token when `tokenInput` is empty, clears the review cursor when the URL changes, saves through `CredentialStore`); `fun requestSync(pull: Boolean)` launches `sync` in the injected scope (the app's, never `GlobalScope`); `status: StateFlow<SyncStatus>`. A `Mutex` makes syncs run one at a time; a request arriving while one runs waits and then runs, finding an empty queue.

1. **No credentials** → `NotConfigured`, no request.
2. **Push** each queued review in `local_seq` order, one `POST /reviews` with the stored fields:

   | Response | Action | Continue? |
   |---|---|---|
   | 201, 200 | `markSynced` with the returned review; `applyServerCard(card)` (server wins + replay) | yes |
   | 409 (`id_conflict`), 422, other 4xx except 401/408/429 | `markRejected("<status> <detail.code or field>")`; never sent again | yes |
   | 401 | stop, result `Unauthorized`, no pull | no |
   | 408, 429, 5xx, timeout, network error | stop, result `Offline` / `ServerError`; the review stays queued, order kept | no |

   A rejected review's local effect on its card disappears at the next pull (server state wins); rejected rows stay visible as a count on the home screen for inspection.
   **Note from #5's review (orchestrator decision):** after any rejection in a push, the engine MUST run the pull (`replaceContent`) in the same sync, even when the caller asked for push only, so a rejected review never keeps changing its card's schedule; `markSynced` now takes only the `ServerReview` (its `id` names the row) and changes only `queued` rows.
3. **Pull** (if `pull` and the push completed): §2, then `GET /session/today?tz=<zone.id>` for `max_reviews` and the server's counts. Store everything with #5's `LocalStore.replaceContent(…, maxReviews, meta = cursor + server session)`.
4. Record `last_sync_at` (on success) or `last_sync_error` (a kind: `offline`, `unauthorized`, `server_error`, `cursor_stuck`, `bad_response`) and publish the status.

**Conflicts in one line:** after a sync the server's card state wins; local queued reviews are replayed on top in recorded order; a queued review older than the card's last review (server or local) is history only, on both sides.

**Triggers:** app start (`LaunchedEffect` in `App`, pull), after `recordReview` (push only — #6 calls `requestSync(pull = false)`), "Sync now" (pull), saving settings (pull). These UI triggers are thin and checked by hand on the CI APK (install, enter settings, toggle airplane mode); the engine behaviour behind them is covered by `SyncEngineTest`. No WorkManager: the gate makes Edgar open the app daily, which syncs; a background job can come with #7 if the gate needs it.

**Client config:** `HttpTimeout` (connect 10 s, request 30 s); `ContentNegotiation` JSON with `ignoreUnknownKeys = true` (backend additions must not break the phone) and `explicitNulls = false`; `Authorization: Bearer <token>` added per request from `CredentialStore.load()`; no Ktor `Logging` plugin. Errors map to the kinds above; exception messages are never shown or stored (they can carry the URL; the token is only ever in the header).

## 4. Versions

| Library | Version | Note |
|---|---|---|
| Ktor (`client-core`, `client-content-negotiation`, `serialization-kotlinx-json`, `client-okhttp`, `client-darwin`, `client-mock`) | 3.0.1 | Built with Kotlin 2.0.21; needs kotlinx-coroutines 1.9.0, which #5 adds |
| kotlinx-coroutines-android | 1.9.0 | `Dispatchers.Main` on Android |

Catalog additions only. **Task 2's CI run confirms them**; if Ktor 3.0.1 does not resolve or compile, fall back to Ktor 2.3.12 (same client, `MockEngine` and content-negotiation API for what is used here) and record it under "Changes during implementation".

## 5. Backend URL and device token

- **Entered once** in the settings screen (URL field, token field with `PasswordVisualTransformation`, Save). `BackendSettings.validate(url, token)` returns field errors:
  - URL: the host is lowercased and a trailing `.` removed first (Android's network security config matches hosts case-insensitively and without the root dot, so the check and the config agree). Then `https://<host>[:port]` for any host, or `http://<host>[:port]` only when the host ends in `.ts.net` and is not `ts.net` itself (Tailscale MagicDNS; WireGuard already encrypts that path; `evil-ts.net` fails the suffix check because the suffix includes the dot). No user info, path other than `/`, query or fragment; a trailing `/` is dropped. The normalised URL is what is stored.
  - Token: 20–512 characters of `[A-Za-z0-9_-]` (what `secrets.token_urlsafe` produces), so it is always a valid header value.
- **Android cleartext:** `res/xml/network_security_config.xml` keeps cleartext off by default and permits it for `ts.net` with `includeSubdomains`. A raw `100.x.y.z` URL is rejected by validation (an IP range cannot be allowed in that file). Orchestrator decision (2026-12-01), recorded as a dated amendment to ADR-0001's Hosting row: plain HTTP to `*.ts.net` is enough because Tailscale's WireGuard tunnel already encrypts the transport. Risk: if a `*.ts.net` name resolved outside the tailnet (MagicDNS off, a public DNS answer), the bearer token would travel in clear.
- **Config check:** `scripts/check_network_config.py` (stdlib `xml.etree`, run by the `Learn app APK` job, tests in `scripts/tests/test_check_network_config.py`) fails unless the file exists, `base-config` has `cleartextTrafficPermitted="false"`, and the only `domain-config` permitting cleartext has exactly one `<domain includeSubdomains="true">ts.net</domain>`.
- **Alternative, not built:** `tailscale serve --bg --https=443 http://localhost:8000` on the mini PC gives `https://<machine>.<tailnet>.ts.net` with a Let's Encrypt certificate, so no cleartext exception would be needed (it would need an NFR-03 change, since the backend is then reached through `tailscale serve` rather than its port on the Tailscale address). Switching later is a settings change on the phone (validation already accepts any `https` URL) and removing the `ts.net` entry from `network_security_config.xml`.
- **Storage:** `interface CredentialStore { load(): Credentials?; save(Credentials); clear() }` in `commonMain`, implemented by `expect class PlatformCredentialStore : CredentialStore`.
  - Android `actual` (constructor takes `Context`): an AES-256-GCM key in the Android Keystore (alias `learnunlock_token`, non-exportable); the encrypted token and IV, and the plain URL, in private `SharedPreferences`. `allowBackup="false"` is already set. Chosen over `EncryptedSharedPreferences` because androidx `security-crypto` is deprecated, and over DataStore because nothing here needs a Flow. ~50 lines, no new dependency.
  - Android decryption failure (key invalidated, prefs restored from elsewhere, `AEADBadTagException` or any `GeneralSecurityException`): `load()` clears the stored entry and returns null, so the engine reports `NotConfigured` and the status says to open Settings.
  - iOS `actual`: in-memory only (not persisted) until iOS ships; Keychain then.
- **Never logged or shown:** `Credentials.toString()` prints `Credentials(url=…, token=***)`; no HTTP logging; status and error kinds carry no exception text; the settings screen never pre-fills the token (an empty token field on Save keeps the stored one).
- Android code here is thin and not unit-tested (Keystore needs a device); its behaviour is checked by installing the CI APK.

## 6. Home screen status

`syncStatusLines(status, zone): List<String>` (pure, from `Strings`; `zone` formats the last sync time): "Not set up — open Settings" or "Last sync: <local time>"; "Waiting to sync: N"; "Not accepted: N" (only when > 0); the last error kind as a sentence; "On this phone: N reviews, new lesson: <title or none>"; "Server: N reviews due" (from the last pull). Labels are `Strings` entries (`syncNotConfigured`, `syncLastSync`, `syncQueued`, `syncRejected`, `syncErrorOffline`, `syncErrorUnauthorized`, `syncErrorServer`, `syncErrorCursorStuck`, `syncErrorBadResponse`, `syncOnPhone`, `syncServer`, `syncNow`, `settingsTitle`, `settingsUrl`, `settingsToken`, `settingsSave`, …); numbers and times are separate list items or appended outside the `Strings` constant, so no string template sits in a `Text(...)` call. The card has "Sync now" and "Settings" buttons (≥ 48 dp). Navigation is a `remember`ed screen enum in `App`; no navigation library.

## 7. Tests

| Seam | Where | Runs |
|---|---|---|
| `GET /reviews`, `max_reviews` | `backend/tests/api/test_fr19_reviews_list.py`, `backend/tests/api/test_fr19_session_limit.py` | CI `Backend tests` |
| `LearnApi` | `commonTest/.../data/remote/LearnApiTest.kt` (MockEngine, `runTest`) | CI `Learn app APK` |
| `SyncEngine` | `commonTest/.../sync/SyncEngineTest.kt` (MockEngine + #5's in-memory store, injected clock and zone) | CI |
| `BackendSettings`, `syncStatusLines`, `Strings` | `commonTest/.../domain/settings/`, `domain/sync/`, existing `StringsTest` | CI |
