# learnApp — Learn to Unlock

Kotlin Multiplatform + Compose Multiplatform app. Android first; iOS targets are declared so the module stays iOS-ready (CI compiles `:learnApp:compileKotlinIosSimulatorArm64`, nothing links or ships yet).

## Layout

- Package and `applicationId`: `lt.ekdev.learnunlock`.
- `src/commonMain/kotlin/lt/ekdev/learnunlock/`
  - `App.kt` — shared entry point `App(deps)` (`MainActivity` on Android, `MainViewController` on iOS build `AppDependencies` once per process); screen switching is a remembered enum, no navigation library.
  - `data/local/` — SQLDelight `LocalStore` (FR-10). `data/remote/` — Ktor `LearnApi` and DTOs (FR-19). `data/settings/` — `CredentialStore` (`PlatformCredentialStore`: Android Keystore AES-GCM; iOS in memory).
  - `sync/SyncEngine.kt` — push the queue, pull content, status `StateFlow` (FR-19).
  - `session/SessionController.kt` — runs today's session on the store: plan in meta `session_plan`, answers via `recordReview`, push-only sync per answer, `progressToday()` for the gate (FR-18).
  - `domain/` — plain Kotlin decisions, no Compose or Android imports, tested in `commonTest`. `domain/session/` holds `SessionBuilder` (FR-01) and the session's `SessionPlan`, `SessionProgress`, `SessionMachine` and `Answers`; `domain/markdown/` the lesson Markdown parser (no HTML, no image loading, only `http(s)` links open).
  - `text/Strings.kt` — every UI string (plain Kotlin, so `domain/` can use it without importing `ui/`); list each new string in `Strings.all` too.
  - `ui/` — Compose screens; `ui/theme/` the Material 3 light/dark theme; `ui/session/` the session screen and its card, lesson and complete views; `ui/markdown/` `markdownItems` for a lazy list. `scripts/check_no_remote_media.py` fails CI on `AsyncImage`, `coil` or `WebView` under `commonMain`.
- `src/commonTest/kotlin/` — `kotlin.test`, run on the JVM with `./gradlew :learnApp:testDebugUnitTest`. Name tests after the requirement: `fun nfr04_morningGreeting()`.
- `src/androidMain/` — thin Android glue: `MainActivity`, manifest, resources.
- `src/iosMain/` — `MainViewController`.

## Conventions

- **English UI, one place (NFR-04):** every string shown in Compose comes from `text/Strings.kt`. Never a string literal in a `Text(...)` call or a `contentDescription = "..."` anywhere in `commonMain`; CI (`scripts/check_ui_literals.py`) fails the build on it, and on a `Strings` entry missing from `Strings.all`. The only Android resource string is the launcher label `app_name` in `res/values/strings.xml`.
- Dates and times use `kotlinx-datetime` with the device time zone (`TimeZone.currentSystemDefault()`).
- Decisions live in `domain/` and get `commonTest` tests; Android classes stay thin.
- Touch targets ≥ 48 dp; every screen must work in dark mode.
- **Never log the device token** or show it: no Ktor `Logging` plugin, no exception text in sync status or stored errors, `Credentials.toString()` stays redacted. Cleartext HTTP only to `*.ts.net` (`res/xml/network_security_config.xml`, checked by `scripts/check_network_config.py`).
- Versions come from the shared `gradle/libs.versions.toml`; add entries, never change Laivavedys's.
- Don't touch `composeApp/` or `iosApp/` (Laivavedys) from a learnApp change.

## Signing

- `debug.keystore` is a committed **debug-only** key (password `android`), so each CI APK installs over the previous one. Debug keys are not secret.
- A release keystore and its passwords must **never** be committed; they go in env/CI secrets only (SEC-02).

## Verifying

No Android SDK in the sandbox: push and read CI (`scripts/ci-status.sh <branch>`, job `Learn app APK`). Failures appear as `::error` annotations produced by `scripts/gradle_annotations.py`.
