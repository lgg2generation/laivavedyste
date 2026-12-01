## ADDED Requirements

### Requirement: NFR-04 App UI in English
The Learn to Unlock app SHALL show its user interface in English. Every user-facing string MUST come from the single `Strings` object in `commonMain`, and the Android app MUST be installed under the package `lt.ekdev.learnunlock` with the label "Learn to Unlock".

#### Scenario: App is labelled in English
- **WHEN** the CI job builds the debug APK
- **THEN** `aapt2 dump badging` reports package `lt.ekdev.learnunlock` and application label `Learn to Unlock`, otherwise the job fails

#### Scenario: Home screen strings are English
- **WHEN** the home screen's strings are read from `Strings`
- **THEN** the app title is "Learn to Unlock", the card title is "Today's session", and every string in `Strings` is non-blank printable ASCII

#### Scenario: Morning greeting
- **WHEN** the local hour in the device time zone is between 5 and 11 inclusive
- **THEN** `greetingFor(hour)` returns "Good morning"

#### Scenario: Afternoon greeting
- **WHEN** the local hour is between 12 and 17 inclusive
- **THEN** `greetingFor(hour)` returns "Good afternoon"

#### Scenario: Evening greeting
- **WHEN** the local hour is between 18 and 23, or between 0 and 4
- **THEN** `greetingFor(hour)` returns "Good evening"

#### Scenario: Invalid hour is rejected
- **WHEN** `greetingFor` is called with an hour outside 0–23
- **THEN** it throws `IllegalArgumentException`
