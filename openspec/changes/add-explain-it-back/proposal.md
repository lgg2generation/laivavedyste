# Change: add-explain-it-back

## Why

Explaining an idea out loud is stronger practice than recalling a short answer. FR-15 asks for explain-it-back cards: Edgar speaks (or types) his explanation, the phone turns it into text on the device, and a model grades it against the lesson. Edgar chose Android's on-device `SpeechRecognizer` and Claude through the backend (ADR-0001). The backend half (grading, `POST /grades`, `explain_back` cards and seed content) is `add-explain-grading`; this change is the app half. Today the app shows an `explain_back` card as a recall card (FR-18).

## What changes

- **Card flow (`domain/session/`, pure):** `CardKind.Explain`; card steps answering → grading → result; events for heard text, "Check", a grade arriving and "Rate myself"; effect `RequestGrade`; `RecordReview` carries the review id drawn at "Check" (`design.md` §1–§2). `appendHeard` joins recognized text.
- **Grade client:** `LearnApi.postGrade` / `getGrade` and DTOs; `ExplainGrader` interface with `ApiExplainGrader` (POST, poll every second for up to 30 s, everything unexpected → `Unavailable`) (`design.md` §3).
- **Controller:** `SessionController` takes an `ExplainGrader` (default: always `Unavailable`), draws the review id, runs grade requests in its scope and feeds the result back; `LocalStore.recordReview(id = …)`. Daily, practice and redo rounds all get it through `AppDependencies`. A card reopened while its grade is pending starts again with an empty field.
- **Speech:** `SpeechModes.choose` (pure); `SpeechInput` interface in `commonMain` with `AndroidSpeechInput` (on-device recognizer only, API 31+ when available; otherwise typing only; `en-US`; partial results; no audio leaves the device) and an iOS stub (`TypeOnly`); `RECORD_AUDIO` permission requested on the first microphone tap; manifest `<queries>` for `RecognitionService` (`design.md` §4).
- **UI:** `ui/session/ExplainCardView.kt` (field, microphone, "Check", grading progress with "Rate myself", result with score, feedback, missing points, reference answer and the suggested rating marked); new strings in `Strings.kt`.
- **No audio:** `scripts/check_no_audio_capture.py` (stdlib) in the `Learn app APK` job.

## Dependencies

- `add-explain-grading` merged (the `POST /grades` / `GET /grades/{id}` API, `explain_back` cards and the seed's explain cards to try it on).
- #8 `add-rich-media` merged first: it is being built in parallel in `learnApp/` and touches the same session screen, `Strings.kt`, the manifest and possibly `LearnApi`. Starting after it keeps this change a plain addition (`design.md` §7).
- Through #6/#7: `SessionMachine`, `SessionController` (modes), `sanitizeAnswerText`, `GateRules.isRealAnswer`, `AppDependencies`.

## Requirement IDs

- FR-15 Explain-it-back cards — `specs/app/spec.md` (ADDED)
- FR-18 Session screen — `specs/app/spec.md` (MODIFIED: `explain_back` is no longer shown as recall; FR-15's recording rules apply to it)

FR-07 is used as written (an explain answer with text counts like a typed one; a scenario pins it). FR-10 holds: `recordReview` with a caller-supplied id still stores a client-generated version-4 UUID. FR-19 is unchanged (`answer_mode` `spoken` already passes through sync). NFR-02 holds: grading goes only to the backend.

## Test seams

- **Pure Kotlin** (`commonTest`): `SessionMachine.reduce` explain transitions, `appendHeard`, `SpeechModes.choose`, `GateRules` with spoken answers.
- **Grade client:** `ApiExplainGrader` over a Ktor `MockEngine` with `runTest` virtual time; recorded requests (method, URL, headers, JSON body, virtual timestamps).
- **App wiring:** `AppDependencies.create` with a `MockEngine` and stored credentials (daily, practice and redo controllers send `POST /grades`).
- **Controller and store:** `SessionController` on the in-memory `LocalStore` with a test clock and a scripted `FakeExplainGrader`; observed: states, `queued()` rows, grader calls, `onReviewRecorded` count; `LocalStore.recordReview(id)`.
- **Script:** `scripts/check_no_audio_capture.py` with `scripts/tests` fixtures.
- **By hand on the CI APK** (listed in task 5's commit message): first microphone tap asks for the permission; denying for good leaves typing only with the note; speech appears as partial text and lands in the field; on a Pixel with on-device recognition, recognition works in airplane mode; on a phone without it the card shows typing only; grading online shows a result within a few seconds; airplane mode gives the self-rating fallback; "Rate myself"; 48 dp buttons and dark mode on the explain card.

## Out of scope

- Grading, prompts, budgets and the backend API (`add-explain-grading`).
- Showing late grades (answers recorded offline) in the app; stats on self-rating versus grades.
- Lithuanian or device-language recognition (en-US only for now), audio playback, any stored audio.
- iOS speech input (the iOS stub is type-only), creating explain cards in the app.
- Laivavedys (`composeApp/`, `iosApp/`) and `backend/` are not touched.

## Changes during implementation

None yet.

**Approved:** auto (spec-reviewer Ready), 2026-12-01
