# Laivavedyste repo

**Laivavedys**: Edgar's skipper-exam quiz app (Kotlin Multiplatform + Compose Multiplatform), Lithuanian UI. See `README.md` (in Lithuanian) for features, build and layout.

- `composeApp/` shared code, Android entry point; `iosApp/` Xcode wrapper.
- `data/` and `tools/`: the `.doc` → `questions.json` pipeline and its manual fixes (`tools/README.md`).
- GitHub Actions builds the Android APK and the iOS simulator app on every push; Gradle errors become `::error` annotations via `scripts/gradle_annotations.py`.

The Learn to Unlock app (`learnApp/`, its backend and specs) used to live here and moved to `lgg2generation/learn-to-unlock` on 2026-12-17, with its history. Its blocker still leaves Laivavedys (`lt.laivavedys.testai`) unblocked.
