# Tasks — add-learn-app-shell

- [ ] 1. CI annotation script, test first: pytest in `scripts/tests/` for the four NFR-05 scenarios, then `scripts/gradle_annotations.py` (stdlib only; run locally with `python3 -m pytest`). Laivavedys Android job prints its errors through it. [NFR-05]
- [ ] 2. `learnApp` Gradle module: `build.gradle.kts` (copied from `composeApp`, `lt.ekdev.learnunlock`, debug keystore, kotlinx-datetime, `kotlin.test` in `commonTest`, and `tasks.withType<Test> { testLogging { events("failed"); exceptionFormat = TestExceptionFormat.FULL } }` so failing tests appear in the log), add `kotlinx-datetime` and `kotlin-test` to `gradle/libs.versions.toml` (shared with Laivavedys; new entries only, harmless), `settings.gradle.kts` include, Android manifest + resources (label "Learn to Unlock", theme, icon), `MainActivity`, iOS `MainViewController`. `learnApp/CLAUDE.md` with the module conventions, including: the committed keystore is debug-only; a release keystore must never be committed. [NFR-04]
- [ ] 3. Greeting, test first: `commonTest` tests for the greeting scenarios at the boundaries 4/5, 11/12, 17/18, 23/0, and invalid -1/24; then `domain/greetingFor`, returning `Strings` values. [NFR-04]
- [ ] 4. Home screen: `ui/Strings.kt` with its test (strings scenario), `ui/theme/Theme.kt` (light/dark), `ui/HomeScreen.kt`, `App()`. [NFR-04]
- [ ] 5. CI job "Learn app APK": `./gradlew :learnApp:testDebugUnitTest :learnApp:assembleDebug`, annotations on failure, fail if `grep -rEn 'Text\(\s*(text\s*=\s*)?"' ` matches under `ui/`, package/label check with `aapt2` (it is at `$ANDROID_HOME/build-tools/<ver>/aapt2`, not on PATH; take the newest version), upload `learn-unlock-debug-apk`. [NFR-04, NFR-05]
- [ ] 6. iOS check: in the existing macOS job add a step `./gradlew :learnApp:compileKotlinIosSimulatorArm64` so `iosMain` compiles; Laivavedys's steps unchanged. [NFR-04]
- [ ] 7. CI green on `change/add-learn-app-shell`.
- [ ] 8. `test-runner`, then `code-reviewer`; fix Blocking findings.
- [ ] 9. Archive: deltas into `openspec/specs/app/spec.md`, folder to `archive/`, register NFR-04 and NFR-05 → Spec, backlog #1 → Done; land on the default branch.
