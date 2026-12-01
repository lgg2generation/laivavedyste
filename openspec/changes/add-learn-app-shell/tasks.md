# Tasks — add-learn-app-shell

1. [ ] CI annotation script: `scripts/gradle_annotations.py` turns Kotlin `e:` lines, failing tests and Gradle "What went wrong" into `::error` lines with the workspace prefix stripped; pytest in `scripts/tests/` run locally. Laivavedys Android job prints its errors through it. [NFR-04 build check]
2. [ ] `learnApp` Gradle module: `build.gradle.kts` (copied from `composeApp`, `lt.ekdev.learnunlock`, debug keystore, kotlinx-datetime, `kotlin.test` in `commonTest`), `settings.gradle.kts` include, Android manifest + resources (label "Learn to Unlock", theme, icon), `MainActivity`, iOS `MainViewController`, `learnApp/CLAUDE.md`. [NFR-04]
3. [ ] Greeting, test first: `commonTest` tests for the four greeting scenarios, then `domain/greetingFor`. [NFR-04]
4. [ ] Home screen: `ui/Strings.kt` with its test (strings scenario), `ui/theme/Theme.kt` (light/dark), `ui/HomeScreen.kt`, `App()`. [NFR-04]
5. [ ] CI job "Learn app APK": test + assemble, annotations on failure, `aapt2` package/label check, upload `learn-unlock-debug-apk`. [NFR-04]
6. [ ] CI green on `change/add-learn-app-shell`.
7. [ ] `test-runner`, then `code-reviewer`; fix Blocking findings.
8. [ ] Archive: delta into `openspec/specs/app/spec.md`, folder to `archive/`, register NFR-04 → Spec, backlog #1 → Done; land on the default branch.
