## MODIFIED Requirements

### Requirement: NFR-04 App UI in English
The Learn to Unlock app SHALL show its user interface in English. Every string shown inside the Compose UI MUST come from the single `Strings` object in `commonMain`; the only exceptions are the Android launcher label and the accessibility service's label and description (`blocker_service_label`, `blocker_service_description`, shown by Android's settings), which live in `androidMain/res/values/strings.xml`. The Android app MUST be installed under the package `lt.ekdev.learnunlock` with the label "Learn to Unlock".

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
