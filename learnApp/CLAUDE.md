# learnApp — Learn to Unlock

Kotlin Multiplatform + Compose Multiplatform app. Android first; iOS targets are declared so the module stays iOS-ready (CI compiles `:learnApp:compileKotlinIosSimulatorArm64`, nothing links or ships yet).

## Layout

- Package and `applicationId`: `lt.ekdev.learnunlock`.
- `src/commonMain/kotlin/lt/ekdev/learnunlock/`
  - `App.kt` — shared entry point (`MainActivity` on Android, `MainViewController` on iOS).
  - `domain/` — plain Kotlin decisions, no Compose or Android imports, tested in `commonTest`.
  - `ui/` — Compose screens; `ui/Strings.kt` holds every UI string; `ui/theme/` the Material 3 light/dark theme.
- `src/commonTest/kotlin/` — `kotlin.test`, run on the JVM with `./gradlew :learnApp:testDebugUnitTest`. Name tests after the requirement: `fun nfr04_morningGreeting()`.
- `src/androidMain/` — thin Android glue: `MainActivity`, manifest, resources.
- `src/iosMain/` — `MainViewController`.

## Conventions

- **English UI, one place (NFR-04):** every string shown in Compose comes from `ui/Strings.kt`. Never `Text("...")` with a literal under `ui/`; CI fails the build on it. The only Android resource string is the launcher label `app_name` in `res/values/strings.xml`.
- Dates and times use `kotlinx-datetime` with the device time zone (`TimeZone.currentSystemDefault()`).
- Decisions live in `domain/` and get `commonTest` tests; Android classes stay thin.
- Touch targets ≥ 48 dp; every screen must work in dark mode.
- Versions come from the shared `gradle/libs.versions.toml`; add entries, never change Laivavedys's.
- Don't touch `composeApp/` or `iosApp/` (Laivavedys) from a learnApp change.

## Signing

- `debug.keystore` is a committed **debug-only** key (password `android`), so each CI APK installs over the previous one. Debug keys are not secret.
- A release keystore and its passwords must **never** be committed; they go in env/CI secrets only (SEC-02).

## Verifying

No Android SDK in the sandbox: push and read CI (`scripts/ci-status.sh <branch>`, job `Learn app APK`). Failures appear as `::error` annotations produced by `scripts/gradle_annotations.py`.
