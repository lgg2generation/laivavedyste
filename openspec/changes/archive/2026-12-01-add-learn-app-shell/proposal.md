# add-learn-app-shell

## Why

Every later app change (sync, session screen, blocker) needs a place to live and a build that proves it compiles. Learn to Unlock has neither yet: there is no `learnApp` module and no CI job that builds it. Because this sandbox cannot run Gradle, the CI job is also the only way an agent sees compiler and test errors, so it must report them as readable annotations.

## What changes

- New Gradle module `learnApp/` beside Laivavedys's `composeApp/`, same version catalog and setup: Kotlin Multiplatform + Compose Multiplatform, Android and iOS targets (iOS declared so the module stays iOS-ready; CI compiles its Kotlin for the iOS simulator in the existing macOS job, but does not link a framework or build an app). Included in `settings.gradle.kts`.
- Android app: `applicationId` and `namespace` `lt.ekdev.learnunlock`, label "Learn to Unlock", minSdk 24, a fixed debug keystore (copy of `composeApp/debug.keystore`) so each CI APK installs over the previous one.
- Shared Compose `App()` in `commonMain` with a Material 3 light/dark theme and a home screen: app title, a time-of-day greeting and a "Today's session" card with placeholder text. All Compose UI strings in `text/Strings.kt` (moved from `ui/` during implementation); only the Android launcher label lives in `strings.xml`.
- `domain/Greeting.kt`: a plain-Kotlin function returning the `Strings` greeting for the local hour (kotlinx-datetime supplies the hour in the device time zone). First `commonTest` tests with `kotlin.test`.
- `learnApp/CLAUDE.md` with the module's conventions (including: the committed keystore is debug-only; a release keystore must never be committed).
- `gradle/libs.versions.toml`: new entries for `kotlinx-datetime` and `kotlin-test` (shared with Laivavedys; additions only).
- CI job **Learn app APK** in `.github/workflows/build.yml`: `./gradlew :learnApp:testDebugUnitTest :learnApp:assembleDebug`, runs the `scripts/tests` pytest suite, fails via `scripts/check_ui_literals.py` if any `Text(...)` call or `contentDescription` in `commonMain` has a string literal or `Strings.all` is incomplete (replaced the original grep during implementation), checks the APK's package and label with `aapt2` (from `$ANDROID_HOME/build-tools/<ver>/`), uploads artifact `learn-unlock-debug-apk`. On failure, `scripts/gradle_annotations.py` turns Kotlin compiler errors, failing tests and Gradle's "What went wrong" into `::error` annotations (workspace prefix stripped). The existing Laivavedys Android job uses the same script for its annotations; the macOS job gains one step compiling `:learnApp:compileKotlinIosSimulatorArm64`; Laivavedys's own steps are unchanged.

## Requirement IDs

- NFR-04 App UI in English (capability `app`)
- NFR-05 CI reports build failures as annotations (capability `app`, new ID)

## Test seams

- `lt.ekdev.learnunlock.domain.greetingFor(hour: Int): String` — pure function returning a `Strings` value, `commonTest`.
- `lt.ekdev.learnunlock.text.Strings` — object holding every Compose UI string, `commonTest`.
- `scripts/check_ui_literals.py` — `find_literals(source: str)` and `strings_drift(source: str)`, stdlib only, tested with `python3 -m pytest` (`scripts/tests/`); run by CI over `learnApp/src/commonMain/kotlin/`.
- The built debug APK — package name and application label read with `aapt2 dump badging` in the CI job.
- `scripts/gradle_annotations.py` — `annotations(log: str, workspace: str) -> list[str]`, the script uses only the stdlib; tested with `python3 -m pytest` (`scripts/tests/`).

## Out of scope

- Any real session content, backend calls, local storage, the blocker (changes 5–7).
- Linking the iOS framework or building an iOS app for `learnApp` in CI (only Kotlin compilation for the simulator).
- Compose UI tests (instrumented or `runComposeUiTest`); the screen is placeholder text.
- Localisation beyond English; app icon artwork beyond a simple vector.
- Any change to `composeApp/` or `iosApp/`, or to Laivavedys's existing CI steps beyond printing annotations.

## Changes during implementation

From code-reviewer's Should-fix findings (2026-12-01):

- The literal-text check is `scripts/check_ui_literals.py` instead of a `grep`: the grep missed `Text(` calls whose literal sits on a later line or after another argument, and passed silently if the folder was renamed. The script scans all of `commonMain/kotlin`, ignores comments, also flags `contentDescription = "..."` literals, fails if the folder is missing, and checks that `Strings.all` lists every declared string. NFR-04's "No hard-coded UI text" scenario is reworded and a "Strings list is complete" scenario added.
- `Strings` moved from `ui/` to `lt.ekdev.learnunlock.text`, so `domain/` no longer imports `ui/`.
- The Learn app APK job runs the `scripts/tests` pytest suite, so the NFR-05 tests run in CI.
- `gradle_annotations.py`: a "What went wrong" block runs to the next `* ` section (or `BUILD FAILED`), keeping blank lines inside it, and Kotlin errors may have a colon after the column (`.kts` form).

**Approved:** auto (spec-reviewer Ready), 2026-12-01
