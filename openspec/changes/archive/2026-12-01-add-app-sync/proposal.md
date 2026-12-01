# Change: add-app-sync

## Why

After #5 `add-app-store` the phone can review offline and build today's session from its own store, but the store is empty and the queue never leaves the phone. This change connects the two: it sends queued reviews to the backend whenever it is reachable, pulls content and other devices' reviews, learns the backend's review limit, and lets Edgar enter the backend address and device token once. It was split from the original #5 on the orchestrator's decision (2026-12-01), like #3/#3b.

## What changes

**Backend (small)**
- `GET /session/today` gains `max_reviews` (the `SESSION_MAX_REVIEWS` in effect), so the phone applies the same limit offline.
- `GET /reviews?since=<aware datetime>&limit=<1–1000>`: review rows created at or after `since`, ordered by `created_at`, `id`, so the phone knows every answer (including ones from another device) for the session rule. `ReviewOut` gains `created_at` (#3 does not include it). Index `ix_reviews_created_at` in a new Alembic revision.

**App (`learnApp`)**
- Ktor client 3.0.1 (OkHttp on Android, Darwin on iOS, `MockEngine` in tests) with kotlinx.serialization; `data/remote/LearnApi.kt` for `POST /reviews`, `GET /topics|lessons|cards`, `GET /reviews?since=`, `GET /session/today?tz=`.
- `sync/SyncEngine.kt`: one sync at a time; push the queue in recorded order with the outcome rules of `add-fsrs-scheduling` `design.md` §4 (server wins, then replay through #5's `LocalStore.applyServerCard`), then an all-or-nothing full pull into `LocalStore.replaceContent`. Triggers: app start, after each recorded review (push only), "Sync now", saving settings. No WorkManager.
- Settings screen: backend URL (`https`, or `http` only to a `*.ts.net` Tailscale MagicDNS name) and device token. The token is kept by `expect`/`actual` `PlatformCredentialStore` (Android: Keystore AES-GCM key + private prefs; iOS: in-memory until iOS ships) and never logged or shown. `network_security_config.xml` allows cleartext only for `ts.net`, checked in CI by a new stdlib script; `INTERNET` permission. ADR-0001 carries a dated amendment recording plain HTTP over the tailnet.
- Home screen: a sync status card (last sync, queued, rejected, last error; today's review count on the phone and from the server) with "Sync now" and "Settings". Strings in `Strings.kt`.

## Dependencies

Backlog #5 `add-app-store` (`LocalStore`, `Fsrs`, `SessionBuilder`, SQLDelight and coroutines dependencies), and through it #3 `add-fsrs-scheduling` (`POST /reviews`, `ReviewOut`), #3b `add-daily-session` (`GET /session/today`) and #4 `add-seed-content` (`LessonOut.position`). Starts only after #5 is merged; rebase onto it first. Backlog #6 `add-session-screen` builds on this change.

## Requirement IDs

- FR-19 Sync with the backend — `specs/sync/spec.md` (ADDED to capability `sync`, which #5 creates). New ID, added to the register as *Planned* in the commit that split #5.

FR-01 is not modified again: the `max_reviews` field is specified in FR-19, which names the endpoint.

## Test seams

- **Backend HTTP API** through `TestClient` on the CI Postgres: `GET /session/today` (`max_reviews`), `GET /reviews`.
- **HTTP client and sync** `LearnApi` / `SyncEngine` with Ktor `MockEngine`: recorded requests (method, path, query, `Authorization` header, JSON body) and scripted responses; #5's in-memory store; injected clock and time zone.
- **Pure Kotlin functions** (`commonTest`): `BackendSettings.validate(url, token)`; `syncStatusLines(status, zone)`; `Credentials.toString()`.
- **Script** `scripts/check_network_config.py` (stdlib), tested with `python3 -m pytest scripts/tests` and run on the repository file by the `Learn app APK` job.
- **By hand on the CI APK:** the UI triggers (sync on start, "Sync now", Save) and the Android Keystore store; the engine behind them is covered by `SyncEngineTest`.

## Out of scope

- The session screen and answering cards (#6); the gate (#7). #6 calls `LocalStore.recordReview` then `SyncEngine.requestSync(pull = false)`.
- WorkManager or other background sync, connectivity listeners.
- Incremental content pull (`updated_at` cursors and tombstones); content is pulled in full (`design.md` §2).
- HTTPS through `tailscale serve` (described in `design.md` §5 as an alternative, not built); iOS Keychain storage; linking the iOS framework.
- Laivavedys untouched.

## Changes during implementation

- `ReviewOut.created_at` already existed (#3 added it with `POST /reviews`), so task 1 adds only `max_reviews`, the `GET /reviews` route and the index.
- Alembic revision id `0005` with `down_revision = "0003"`: the news pipeline (#9) is built in parallel and adds its own revision after `0003`; the orchestrator re-points `0005`'s `down_revision` at the real head when landing.
- Ktor 3.0.1 resolved and compiled with Kotlin 2.0.21 on Android and iOS; no fallback to 2.3.12.
- `Credentials` was created in task 3 (`LearnApi` takes it per call) rather than task 4; task 4 added the validation beside it.
- `LocalStore` gains `metaValue`/`putMeta`/`removeMeta` (sync cursor, last sync time and error, the server's due count) and `lessonTitle` (status card); `SettingsResult`, `SyncResult` and `SyncStatus` are new types. The home line "On this phone" shows the phone's `reviews_due_total` next to the server's, so the two are comparable.
- A `GET` answered with a 4xx other than 401/408/429 ends the sync as `bad_response`; 408 and timeouts map to `offline`, 429 and 5xx to `server_error`. Stored reject reasons keep only a short lowercase code (`[a-z0-9_]{1,40}`) from the body, and the engine also replaces the token in them.
- The cursor check stops on a full page whose last `created_at` is not after the `since` it was asked with (`<=`, which includes the spec's equality).
- `pullReplacesLocalContent` puts the 8 due cards in a second active lesson: with every card in lesson L, L would be today's new lesson and its cards would not count as reviews (FR-01's rule), so the "exactly 5 reviews" check needs them elsewhere; the scenario text in the delta says so.
- IPv6 literal hosts are refused by the URL validation (not in the spec's examples; Tailscale MagicDNS names are what the app expects).
- Review fixes (code and security review, no Blocking):
  - `LearnApi` never follows redirects (`followRedirects = false`; a 3xx is `BadResponse`), so the bearer token cannot be carried to another host.
  - Android credential store: a failed `save()` deletes the Keystore alias and retries once with a new key, then throws `CredentialStorageException` (no message); an unchecked `commit()` result is now checked; `load()`'s failure branch deletes the alias too. `saveSettings` maps any storage failure to `SettingsResult.Failed(Strings.settingsSaveFailed)`.
  - `res/xml/data_extraction_rules.xml` (manifest `android:dataExtractionRules`) excludes the credential prefs from cloud backup and device transfer on Android 12+.
  - `scripts/check_network_config.py` also rejects `<certificates src="user"/>` anywhere and `overridePins`, computes inherited `cleartextTrafficPermitted` for nested `domain-config`, and checks that the manifest references `@xml/network_security_config`; fixtures for each.
  - FR-19 text and the "Push-only sync" scenario now say a push-only sync makes no GET request *unless a review was rejected in that sync, which forces the full pull*.
  - New error kind `local_error` (`SyncResult.LocalError`, `Strings.syncErrorLocal`): `sync` catches non-cancellation exceptions from the store or credential storage and records the kind, never exception text; the app scopes carry a silent `CoroutineExceptionHandler`. Tests: a closed database and a throwing credential store give the error status, not a crash.
  - The start-of-app sync runs once per process (`SyncEngine.start()` from `AppDependencies.create`), not in a `LaunchedEffect`; the screen enum uses `rememberSaveable`.
  - Task 9 says to re-point `0005`'s `down_revision` at the current head and check `alembic heads` shows one.
  - Nits: `LocalStore.applyAccepted` does markSynced + server card + replay in one transaction; `SettingsScreen` reads the stored URL via `SyncEngine.storedUrl()` (no credential-store parameter) and saves through `SyncEngine.submitSettings` in the app scope with a "Saving..." state; `ix_reviews_created_at` is on `(created_at, id)`; the tautological `clears` assertion is gone.

**Approved:** auto (spec-reviewer Ready), 2026-12-01
