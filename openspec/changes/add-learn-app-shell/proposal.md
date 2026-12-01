# add-learn-app-shell

## Why

Every later app change (sync, session screen, blocker) needs a place to live and a build that proves it compiles. Learn to Unlock has neither yet: there is no `learnApp` module and no CI job that builds it. Because this sandbox cannot run Gradle, the CI job is also the only way an agent sees compiler and test errors, so it must report them as readable annotations.

## What changes

- New Gradle module `learnApp/` beside Laivavedys's `composeApp/`, same version catalog and setup: Kotlin Multiplatform + Compose Multiplatform, Android and iOS targets (iOS declared so the module stays iOS-ready; not built in CI yet). Included in `settings.gradle.kts`.
- Android app: `applicationId` and `namespace` `lt.ekdev.learnunlock`, label "Learn to Unlock", minSdk 24, a fixed debug keystore (copy of `composeApp/debug.keystore`) so each CI APK installs over the previous one.
- Shared Compose `App()` in `commonMain` with a Material 3 light/dark theme and a home screen: app title, a time-of-day greeting and a "Today's session" card with placeholder text. All UI strings in `ui/Strings.kt`.
- `domain/Greeting.kt`: a plain-Kotlin function choosing the greeting from the local hour (kotlinx-datetime supplies the hour in the device time zone). First `commonTest` tests with `kotlin.test`.
- `learnApp/CLAUDE.md` with the module's conventions.
- CI job **Learn app APK** in `.github/workflows/build.yml`: `./gradlew :learnApp:testDebugUnitTest :learnApp:assembleDebug`, checks the APK's package and label with `aapt2`, uploads artifact `learn-unlock-debug-apk`. On failure, `scripts/gradle_annotations.py` turns Kotlin compiler errors, failing tests and Gradle's "What went wrong" into `::error` annotations (workspace prefix stripped). The existing Laivavedys Android job uses the same script for its annotations; nothing else in Laivavedys changes.

## Requirement IDs

- NFR-04 App UI in English (capability `app`)

## Test seams

- `lt.ekdev.learnunlock.domain.greetingFor(hour: Int): String` — pure function, `commonTest`.
- `lt.ekdev.learnunlock.ui.Strings` — object holding every UI string, `commonTest`.
- The built debug APK — package name and application label read with `aapt2 dump badging` in the CI job.
- `scripts/gradle_annotations.py` — `annotations(log: str, workspace: str) -> list[str]`, pytest with stdlib only (`scripts/tests/`), run locally.

## Out of scope

- Any real session content, backend calls, local storage, the blocker (changes 5–7).
- Building the iOS framework or app for `learnApp` in CI.
- Compose UI tests (instrumented or `runComposeUiTest`); the screen is placeholder text.
- Localisation beyond English; app icon artwork beyond a simple vector.
- Any change to `composeApp/` or `iosApp/`.

## Changes during implementation

None yet.
