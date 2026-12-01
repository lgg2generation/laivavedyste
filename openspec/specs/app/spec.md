# App

## Requirements

### Requirement: NFR-04 App UI in English
The Learn to Unlock app SHALL show its user interface in English. Every string shown inside the Compose UI MUST come from the single `Strings` object in `commonMain`; the only exception is the Android launcher label, which lives in `androidMain/res/values/strings.xml`. The Android app MUST be installed under the package `lt.ekdev.learnunlock` with the label "Learn to Unlock".

#### Scenario: App is labelled in English
- **WHEN** the CI job builds the debug APK
- **THEN** `aapt2 dump badging` reports package `lt.ekdev.learnunlock` and application label `Learn to Unlock`, otherwise the job fails

#### Scenario: Home screen strings are English
- **WHEN** the home screen's strings are read from `Strings`
- **THEN** the app title is "Learn to Unlock", the card title is "Today's session", and every string in `Strings` is non-blank printable ASCII

#### Scenario: No hard-coded UI text
- **WHEN** the CI job runs `scripts/check_ui_literals.py` over `learnApp/src/commonMain/kotlin/`, ignoring comments
- **THEN** it finds no `Text(...)` call with a string literal as a positional argument or as `text = "..."` (across lines, in any argument position) and no `contentDescription = "..."` literal, otherwise the job fails; the job also fails if the scanned folder does not exist

#### Scenario: Strings list is complete
- **WHEN** the CI job compares the strings declared in `text/Strings.kt` with `Strings.all`
- **THEN** they name exactly the same entries, otherwise the job fails

#### Scenario: Morning greeting
- **WHEN** `greetingFor` is called with an hour in 5..11
- **THEN** it returns `Strings.greetingMorning` ("Good morning")

#### Scenario: Afternoon greeting
- **WHEN** `greetingFor` is called with an hour in 12..17
- **THEN** it returns `Strings.greetingAfternoon` ("Good afternoon")

#### Scenario: Evening greeting
- **WHEN** `greetingFor` is called with an hour in 18..23 or 0..4
- **THEN** it returns `Strings.greetingEvening` ("Good evening")

#### Scenario: Invalid hour is rejected
- **WHEN** `greetingFor` is called with an hour outside 0..23
- **THEN** it throws `IllegalArgumentException`

### Requirement: NFR-05 CI reports build failures as annotations
The CI build SHALL report Kotlin compile errors, failing tests and Gradle failures as `::error` annotations, with file paths relative to the repository root, so they are readable through the anonymous GitHub API.

#### Scenario: Kotlin compile error
- **WHEN** the build log contains `e: file:///home/runner/work/<repo>/<repo>/learnApp/src/X.kt:12:5 Unresolved reference: foo`
- **THEN** the script outputs `::error file=learnApp/src/X.kt,line=12,col=5::Unresolved reference: foo`

#### Scenario: Failing test
- **WHEN** the build log contains `GreetingTest > nfr04_morning FAILED` followed by an indented exception line
- **THEN** the script outputs one `::error` line whose message names `GreetingTest > nfr04_morning` and the exception text

#### Scenario: Gradle failure
- **WHEN** the build log contains a `* What went wrong:` block
- **THEN** the script outputs one `::error` line whose message holds that block's text, with newlines encoded as `%0A`

#### Scenario: Clean log
- **WHEN** the build log contains none of the above
- **THEN** the script outputs nothing
