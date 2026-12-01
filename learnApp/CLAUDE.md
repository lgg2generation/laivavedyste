# learnApp — Learn to Unlock

Kotlin Multiplatform + Compose Multiplatform app. Android first; iOS targets are declared so the module stays iOS-ready (CI compiles `:learnApp:compileKotlinIosSimulatorArm64`, nothing links or ships yet).

## Layout

- Package and `applicationId`: `lt.ekdev.learnunlock`.
- `src/commonMain/kotlin/lt/ekdev/learnunlock/`
  - `App.kt` — shared entry point `App(deps)` (`MainActivity` on Android, `MainViewController` on iOS build `AppDependencies` once per process); screen switching is a remembered enum, no navigation library.
  - `data/local/` — SQLDelight `LocalStore` (FR-10). `data/remote/` — Ktor `LearnApi` and DTOs (FR-19). `data/settings/` — `CredentialStore` (`PlatformCredentialStore`: Android Keystore AES-GCM; iOS in memory).
  - `sync/SyncEngine.kt` — push the queue, pull content, status `StateFlow` (FR-19).
  - `session/SessionController.kt` — runs today's session on the store: plan in meta `session_plan`, answers via `recordReview`, push-only sync per answer, `progressToday()` for the gate (FR-18). `SessionMode` `Practice` / `Redo` run practice and redo rounds the same way (meta `practice_plan` / `redo_plan`).
  - `blocker/` — `GateController` (the daily gate on the store: `refresh`, `statusAt` without SQL, `reportForegroundUse`, `flush`, `startEmergency`; meta `gate_usage`, table `emergency_unlock`) and the `FocusGate` interface (FR-05–FR-08).
  - `domain/` — plain Kotlin decisions, no Compose or Android imports, tested in `commonTest`. `domain/session/` holds `SessionBuilder` (FR-01) and the session's `SessionPlan`, `SessionProgress`, `SessionMachine` and `Answers`; `domain/markdown/` the lesson Markdown parser (no HTML, no image loading, only `http(s)` links open). `domain/blocker/` holds `GateRules` (gate, top-ups, anti-gaming, emergency window, `DailyUsage`), `BlockList` (blocked apps and sites, `NEVER_BLOCK`, `siteOf`, `decide`) and `GateText`; `domain/session/` also `PracticePicker` and `RedoPicker`. `domain/media/` holds the rich-media decisions (FR-16, FR-23): `YouTube` (video id, clip, the fixed player page, `playerHeightPx`), `PlayerSample`, `WatchProgress`/`VideoWatch` (80 % rule, meta `video_watch:<lessonId>`), `PlayerNavigation`, `LessonMedia`, `ImagePolicy`, `ZoomState`, `MediaText`. `domain/share/` holds `extractSharedUrl` (first valid http(s) URL, linear scan), `shareNote`, `ShareQueue`, `ShareResult`, `shareToast`, `shareStatusLines` (FR-12).
  - `inbox/InboxController.kt` — the backend inbox (FR-22): runs `domain/inbox/`'s `reduce` on `LearnApi` with credentials read per request, effects in the app scope, one full sync after actions that changed the server; online-only, nothing queued. `count` + `refreshCount()` for the home card.
  - `domain/inbox/` — `InboxEntry` and its rows (`isWeeklyDigest`, `inboxActions`, `inboxRowLines`, `inboxCount`, `inboxButtonLabel`), `safePlainText` (escapes control/format/Hangul-filler characters, keeps emoji; for model-written plain text — URLs use `visibleTarget`), and `InboxMachine` (phases, pending actions, optimistic removal and rollback).
  - `share/ShareOutbox.kt` — shared links on their way to `POST /ingest` (FR-12): meta `share_outbox` (JSON queue, ≤ 50, deduped), `share_rejected` and the daily cap `share_day_count:<date>` (≤ 30 a local day, `share_day`); one flush at a time, in order; sent on share, at start and after each new `lastSyncAt` (`followSyncs`, `SyncEngine` untouched); `counts` for the sync card.
  - `media/` — `ImageFetcher` (own Ktor client on a separate engine: no auth/cookie/Referer, manual redirects, 10 MiB), `LessonImageLoader`, `expect fun decodeImage`.
  - `grading/` — explain-back grades (FR-15, FR-24): `ExplainGrader` (`None` = always self-rated), `Grade`, `GradeOutcome`, `ApiExplainGrader` (`POST /grades`, polls `GET /grades/{id}` each second for up to 30 s; anything unexpected → `Unavailable`), `cutCodePoints`, `plainGradeText` (model text shown as plain text). `speech/SpeechInput` — the explain card's speech interface (`TypeOnlySpeechInput` on iOS); `domain/speech/SpeechModes` decides `OnDevice` vs `TypeOnly`.
  - `text/Strings.kt` — every UI string (plain Kotlin, so `domain/` can use it without importing `ui/`); list each new string in `Strings.all` too.
  - `ui/` — Compose screens; `ui/theme/` the Material 3 light/dark theme; `ui/session/` the session screen and its card, lesson and complete views; `ui/markdown/` `markdownItems` for a lazy list; `ui/blocker/` the block screen content and the home blocker card; `ui/media/` `VideoLessonPanel`, `LessonImageView` (fit-width image + zoom viewer) and `expect fun YouTubeClipPlayer`; `ui/inbox/` the inbox screen (list, reading view) and the home inbox card (`InboxHomeCard`). `scripts/check_no_remote_media.py` fails CI on `AsyncImage`, `coil` or `WebView` under `commonMain` (and on the image loader's names under `ui/markdown/`, `domain/markdown/`).
- `src/commonTest/kotlin/` — `kotlin.test`, run on the JVM with `./gradlew :learnApp:testDebugUnitTest`. Name tests after the requirement: `fun nfr04_morningGreeting()`.
- `src/androidMain/` — thin Android glue: `MainActivity` (extra `open` = `session` / `redo` / `practice`), `AppGraph` (one `AppDependencies` per process, shared with the blocker and the share target), `ShareActivity` (FR-12: exported `ACTION_SEND` `text/plain` target with a translucent theme `Theme.LearnUnlock.Share`, no UI; finishes right after reading the extras, then submits in `AppGraph.scope`, toast from the application context), manifest, resources. `blocker/` — `BlockerService` (AccessibilityService copied from Laivavedys: reads only the foreground package and the Chrome / Samsung Internet address bar; stores and logs nothing, `scripts/check_blocker_logging.py` fails CI on `Log.`/`println` in any `blocker/` folder), `BlockActivity`, `AndroidFocusGate`; `res/xml/blocker_service.xml`.
- `src/androidMain/.../ui/media/YouTubeClipPlayer.android.kt` is the only file that may import `android.webkit`; its lock-down settings are checked by `scripts/check_player_lockdown.py` (FR-16). `media/DecodeImage.android.kt` decodes with bounds + `inSampleSize`.
- `src/androidMain/.../speech/AndroidSpeechInput.kt` creates only `SpeechRecognizer.createOnDeviceSpeechRecognizer` (API 31+, `en-US`); `MainActivity` registers the `RECORD_AUDIO` launcher and attaches it. No audio capture anywhere in `learnApp/src/`, and `SpeechRecognizer`/`RecognizerIntent` only in that file (`scripts/check_no_audio_capture.py`).
- `src/iosMain/` — `MainViewController`, `blocker/IosFocusGate` (stub: no blocking on iOS), `ui/media/YouTubeClipPlayer.ios.kt` (unavailable at once), `media/DecodeImage.ios.kt` (Skia).

## Conventions

- **English UI, one place (NFR-04):** every string shown in Compose comes from `text/Strings.kt`. Never a string literal in a `Text(...)` call or a `contentDescription = "..."` anywhere in `commonMain`; CI (`scripts/check_ui_literals.py`) fails the build on it, and on a `Strings` entry missing from `Strings.all`. The only Android resource strings are the launcher label `app_name` and the accessibility service's `blocker_service_label` and `blocker_service_description` in `res/values/strings.xml` (shown by Android's settings).
- Dates and times use `kotlinx-datetime` with the device time zone (`TimeZone.currentSystemDefault()`).
- Decisions live in `domain/` and get `commonTest` tests; Android classes stay thin.
- Touch targets ≥ 48 dp; every screen must work in dark mode.
- **Never write the word `WebView` anywhere under `commonMain`**, not even in a comment (`check_no_remote_media.py`); common code says "the player". No JavaScript bridge or web-contents debugging anywhere in `learnApp` (`check_player_lockdown.py`).
- **Audio and speech (FR-15):** any new audio or speech dependency (library, permission, recognizer or capture API) needs a security review before it lands; `check_no_audio_capture.py` blocks the known ones in `learnApp/build.gradle.kts` and `gradle/libs.versions.toml`.
- **Never log the device token** or show it: no Ktor `Logging` plugin, no exception text in sync status or stored errors, `Credentials.toString()` stays redacted. Cleartext HTTP only to `*.ts.net` (`res/xml/network_security_config.xml`, checked by `scripts/check_network_config.py`).
- Versions come from the shared `gradle/libs.versions.toml`; add entries, never change Laivavedys's.
- Don't touch `composeApp/` or `iosApp/` (Laivavedys) from a learnApp change.
- **Blocker (FR-09):** only `BlockList.BLOCKED_APPS` and the two browsers' address bars can be blocked (banking and every other unlisted app stay open); `NEVER_BLOCK` (phone, SMS, messaging, maps, settings, own apps) is checked first and must not overlap the blocked list; address-bar text is read into a local, matched by `siteOf` and dropped; no logging in `blocker/` folders.

## Signing

- `debug.keystore` is a committed **debug-only** key (password `android`), so each CI APK installs over the previous one. Debug keys are not secret.
- A release keystore and its passwords must **never** be committed; they go in env/CI secrets only (SEC-02).

## Verifying

No Android SDK in the sandbox: push and read CI (`scripts/ci-status.sh <branch>`, job `Learn app APK`). Failures appear as `::error` annotations produced by `scripts/gradle_annotations.py`.
