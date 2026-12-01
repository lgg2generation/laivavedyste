# Design: add-explain-it-back

App half of FR-15. The backend half and the choice of where grading runs (an async `grader` process, the phone polls; a grade only suggests a rating) are in `add-explain-grading/design.md` §1–§2. This design covers the card flow, the grade client, speech and the shared-file footprint.

## 1. Card flow

```
Answering(text, spoken) ──Check──▶ text blank?  ── yes ─▶ Result(grade = null, asked = false)
                                        │ no
                                        ▼
                              Grading(text, spoken, checkedAt, R) ──grade(R) arrives──▶ Result(grade, asked = true)
                                        │ Rate myself / Unavailable
                                        ▼
                              Result(grade = null, asked = true)
Result ──Rate(n)──▶ pending → RecordReview(id R, rating n, durationMs = checkedAt − shownAt, mode, text)
Result ──Show lesson──▶ lesson (FromCard) ──close──▶ same Result
```

New in `SessionMachine.kt`:

- `CardKind.Explain` (resolved by `SessionController.cardInfo` for type `explain_back`).
- `CardStep.Answering(text, spoken)`, `CardStep.Grading(text, spoken, checkedAt, reviewId)`, `CardStep.ExplainResult(text, spoken, checkedAt, reviewId, grade: Grade?, asked: Boolean)`.
- Events `Heard(text)` (appends with `appendHeard`, sets `spoken`), `Check(at, reviewId)` (the controller stamps the time and draws the UUID, so the machine stays pure), `GradeArrived(reviewId, outcome)`, `RateMyself`. `Type` and `Rate` are reused; `Rate` acts on `ExplainResult`, `Reveal` and `Pick` are ignored on explain cards.
- Effects `RequestGrade(reviewId, cardId, text, mode)`; `RecordReview` gains `id: String?` (null for recall and choice, so FR-18's paths are unchanged).
- `Grade(score, suggestedRating, missingPoints, feedback)` is the domain type the UI renders; `GradeOutcome = Graded(Grade) | Unavailable`.

A blank check still draws a review id (the record needs one) but asks no grade. Again on the result behaves as on a recall card (lesson detour, back at the end of the phase, at most three times), so explain cards cost at most three grades per card per round.

## 2. Controller and store

- `SessionController(…, grader: ExplainGrader = ExplainGrader.None)` — the parameter goes after `onReviewRecorded` with a default so existing tests and #8's call sites compile unchanged.
- `RequestGrade` launches `grader.grade(...)` in the controller's scope and dispatches `GradeArrived` under the controller's mutex; the machine ignores it unless the state is `Grading` with the same id. The typed text is not persisted: a controller opened while a grade is pending (app killed or reopened) shows the card in `Answering` with an empty field, and the old grade's arrival is ignored (its id is not the current one). The orphan live grade on the backend is graded anyway and never linked to a review; that costs one grade's tokens and is accepted.
- `LocalStore.recordReview(..., id: String? = null)`: when given, the id must match `^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$` and not exist (`reviewById`), else `IllegalArgumentException` before any write. Using the grade's id for the review lets the backend link them without a local column or migration.

## 3. Grade client

- `LearnApi.postGrade(creds, GradeRequestDto)` and `getGrade(creds, reviewId)` → `ApiOutcome<GradeDto>`, reusing `call(...)`: no redirects, no logging plugin, tolerant JSON (`ignoreUnknownKeys`). `GradeDto`: `review_id`, `card_id`, `status`, `score?`, `suggested_rating?`, `missing_points?`, `feedback?`, `error?`.
- `ApiExplainGrader(api, credentials: CredentialStore, pollMs = 1000, limitMs = 30_000)`: `withTimeoutOrNull(limitMs)` around POST + `delay(pollMs)` / GET loop, so `runTest` virtual time drives the scenarios. Any `ApiOutcome` other than `Ok`, a `failed` status, or a `done` grade failing `score in 0..3 && suggested_rating == score + 1` → `Unavailable`. Exceptions other than cancellation → `Unavailable`; no text from them is stored or shown. The token never appears in a result.
- Text is cut to its first 4 000 Unicode code points before sending (FR-24 counts code points, like Python's `len`): walk the string with `codePointAt`-style surrogate handling (a pure `cutCodePoints(text, 4000)` in `grading/`), never `take(4000)`, which counts UTF-16 units and could split an emoji. The review keeps up to 20 000 (FR-18).

## 4. Speech input

- `domain/speech/SpeechModes.kt` (pure): `enum SpeechMode { OnDevice, TypeOnly }`, `enum MicPermission { Granted, Requestable, Denied }`, `choose(sdkInt, onDeviceAvailable, permission)`: `OnDevice` only for SDK ≥ 31 with on-device recognition available and the permission not denied for good.
- `speech/SpeechInput.kt` (commonMain interface): `mode: StateFlow<SpeechMode>`, `partial: StateFlow<String>`, `start(onFinal: (String) -> Unit)`, `stop()`. The explain card sends each final text as `SessionAction.Heard`.
- `androidMain/speech/AndroidSpeechInput.kt`: `SpeechRecognizer.isOnDeviceRecognitionAvailable(context)` (API 31+, guarded by `Build.VERSION.SDK_INT`) feeds `choose`; creates the recognizer only with `SpeechRecognizer.createOnDeviceSpeechRecognizer` (never `createSpeechRecognizer`) on the main thread per listening session and destroys it on `stop()`/dispose; intent `ACTION_RECOGNIZE_SPEECH`, `LANGUAGE_MODEL_FREE_FORM`, `EXTRA_LANGUAGE = "en-US"`, `EXTRA_PARTIAL_RESULTS = true`; `onBufferReceived` ignores its buffer; errors end listening and leave the field as it is (no error text from the recognizer is shown). Permission: `MainActivity` registers an `ActivityResultContracts.RequestPermission` launcher and hands it to `AppGraph`'s speech input; `shouldShowRequestPermissionRationale` and a stored "asked once" flag tell `Requestable` from `Denied`.
- Manifest: `<uses-permission android:name="android.permission.RECORD_AUDIO"/>` and `<queries><intent><action android:name="android.speech.RecognitionService"/></intent></queries>` (package visibility of the recognition service on Android 11+).
- `iosMain`: `IosSpeechInput` with mode `TypeOnly`.

**Privacy.** Edgar's answer was "Android on-device speech-to-text", so only the on-device recognizer is used and no audio leaves the device. A phone below Android 12 (API 31), or without an on-device model for `en-US`, gets typing only (`Strings.explainTypeOnly`); the system recognizer with `EXTRA_PREFER_OFFLINE` was rejected because it may still send audio to an online service. The app itself never captures audio (no `MediaRecorder`/`AudioRecord`, checked in CI). ADR-0001's speech row is reworded to match (amendment in `add-explain-grading/design.md` §10).

## 5. UI

`ExplainCardView` (new file) renders the three steps; `SessionScreen` routes `CardKind.Explain` to it (one `when` branch). Strings (appended at the end of `Strings.kt` and `Strings.all` in one block, to keep merges with other changes trivial): `explainHint` ("Explain it in your own words"), `explainSpeak`, `explainStopListening`, `explainCheck`, `explainGrading` ("Checking your explanation..."), `explainRateMyself`, `explainScore` (score of 3), `explainMissing`, `explainSuggested`, `explainGradeUnavailable` ("Couldn't grade this now. Rate yourself."), `explainTypeOnly` ("Speech needs on-device recognition. Type your answer."), `explainYourAnswer`.

## 6. No audio check

`scripts/check_no_audio_capture.py <dir>` (stdlib, modelled on `check_no_remote_media.py`): fails on `MediaRecorder`, `AudioRecord`, `EXTRA_AUDIO_SOURCE`, `EXTRA_AUDIO_INJECT_SOURCE` in `.kt`/`.kts`/`.xml` files, naming file and word; fails on a missing folder. One step in `build.yml`'s `Learn app APK` job and fixtures in `scripts/tests/`.

## 7. Shared files and #8

Existing files this change edits, each with a small additive change: `SessionMachine.kt` (types, `onCard` branches), `SessionController.kt` (grader parameter, `cardInfo` kind, effect handling), `LocalStore.kt` (`id` parameter), `LearnApi.kt` / `Dto.kt` (two calls, two DTOs), `AppDependencies.kt` and `AppGraph.kt` (wiring), `SessionScreen.kt` (one branch), `Strings.kt` (one block), `AndroidManifest.xml`, `MainActivity.kt` (permission launcher), `.github/workflows/build.yml` (one step). Everything else is new files. Because #8 edits several of the same files, this change starts after #8 lands (proposal: Dependencies) and rebases on it, instead of merging two parallel edits of the session screen.

## 8. Language

`en-US` because lessons, cards and the grader's reference are English. Explaining in Lithuanian would need an on-device `lt-LT` model (support varies) and works for the grader, which compares meaning; left as an open decision for Edgar.
