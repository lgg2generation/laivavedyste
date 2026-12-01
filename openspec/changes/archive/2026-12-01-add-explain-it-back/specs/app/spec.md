## ADDED Requirements

### Requirement: FR-15 Explain-it-back cards
The app SHALL let Edgar answer an `explain_back` card by explaining its idea in his own words, spoken or typed, and SHALL have the explanation graded against the lesson by the backend (FR-24) when it is reachable, falling back to rating himself when it is not. The grade only suggests a rating; the rating Edgar taps is the one recorded.

**Answering.** An `explain_back` card SHALL show its prompt, a text field and, when speech input is offered, a microphone button. Speech SHALL be recognized on the device only. The choice SHALL be made by `SpeechModes.choose(sdkInt, onDeviceAvailable, permission)`: `OnDevice` when the SDK is 31 or higher, on-device recognition is available (`SpeechRecognizer.isOnDeviceRecognitionAvailable`) and the `RECORD_AUDIO` permission is granted or can still be requested (Android asks on the first tap); `TypeOnly` otherwise — there is no fallback to a recognizer that may use the network. On Android, `OnDevice` SHALL use `SpeechRecognizer.createOnDeviceSpeechRecognizer` with language `en-US` and partial results, which are shown under the field and not stored. Each final result SHALL be appended to the field by `appendHeard` (both sides trimmed, one space between, a blank result changes nothing); the field stays editable. In `TypeOnly` mode the card SHALL show `Strings.explainTypeOnly` and no microphone button. No audio SHALL leave the device, and the app MUST NOT record or store audio: only recognized text leaves the on-device recognizer, and the `Learn app APK` CI job SHALL fail when a `.kt`, `.kts` or `.xml` file under `learnApp/src/` mentions `MediaRecorder`, `AudioRecord`, `EXTRA_AUDIO_SOURCE`, `EXTRA_AUDIO_INJECT_SOURCE` or `createSpeechRecognizer`, when a file other than `androidMain/.../speech/AndroidSpeechInput.kt` mentions `SpeechRecognizer`, `RecognizerIntent`, `ACTION_VOICE_SEARCH_HANDS_FREE` or `ACTION_WEB_SEARCH`, or when `learnApp/build.gradle.kts` or `gradle/libs.versions.toml` names a known audio-capture or speech library (Vosk, Whisper, PocketSphinx, Picovoice and the like); a new audio or speech dependency needs a security review. "Check" ends the answering step. The field's text lives only in the session state: when the app is reopened while a grade is pending (or before "Check"), the card is shown again in its answering step with an empty field, and the pending grade is ignored.

**Grading.** On "Check" the controller SHALL draw a new version-4 UUID as the answer's review id. When the sanitized text (FR-18's `sanitizeAnswerText`) is not null, it SHALL ask its `ExplainGrader` for a grade and show a grading state with a "Rate myself" button; with a null text it SHALL ask for nothing and show the result without a grade. `ApiExplainGrader` SHALL send `POST /grades` with exactly `review_id`, `card_id`, `answer_text` (the sanitized text cut to its first 4 000 Unicode code points, never splitting a surrogate pair) and `answer_mode`, then `GET /grades/{review_id}` once a second until the grade is `done` or `failed` or 30 seconds have passed since the POST was sent, with the stored bearer token and no request after that; it SHALL return `Graded(score, suggestedRating, missingPoints, feedback)` for a `done` grade whose `score` is 0–3 and `suggested_rating` is `score + 1`, and `Unavailable` for everything else — no stored credentials (no request is made), a network error, any response other than 200/202, a `failed` grade, a body that cannot be read, or the time limit — without sending a rejected request again. "Rate myself" SHALL stop waiting and show the result without a grade. A grade that arrives for another review id, or after the result is shown, SHALL be ignored.

**Result.** With a grade the card SHALL show the score out of 3, the feedback, the missing points, the card's answer and explanation, Edgar's text and the ratings Again, Hard, Good and Easy with the suggested one marked. Without a grade it SHALL show the card's answer and explanation, Edgar's text and the four ratings, plus `Strings.explainGradeUnavailable` when a grade was asked for. "Show lesson" SHALL be offered on the result and closing it SHALL return to the same result. A rating sent before the result is shown SHALL be ignored, and "Check" SHALL act once.

**Recording.** A rating tapped on the result SHALL record the answer once with `LocalStore.recordReview` with `id` = the review id drawn at "Check", `rating` = the rating tapped, `reviewedAt` = the time of the tap, `durationMs` = the time from the card being shown to "Check", clamped to 0–86 400 000, `answerMode` `spoken` when any recognized text was appended to the field, otherwise `typed`, and `answerText` = the sanitized text; then the app SHALL request a push-only sync, and Again SHALL open the card's lesson before the next card and bring the card back as FR-18 says. `LocalStore.recordReview` SHALL take an optional `id` and MUST reject one that is not a lowercase version-4 UUID or that a stored review already has (`IllegalArgumentException`, nothing queued). An explain-back answer counts toward the gate and top-ups as a typed one does (FR-07): a real answer when its text is not blank and it is not too fast, weighing one whole card. A grade for an answer recorded without one is made later by the backend (FR-24) and is not shown in the app. Every new string SHALL come from `Strings` (NFR-04); the microphone button, "Check", "Rate myself" and the ratings SHALL be at least 48 dp high and work in dark mode, which, with the recognizer, the permission prompt and the partial results, is checked by hand on the CI APK.

The scenarios use `SessionController` on the in-memory `LocalStore` with a test clock, zone `Europe/Vilnius`, a counting `onReviewRecorded` and a scripted `FakeExplainGrader` that records its calls, on the **explain store**: topic T; active lesson X (text body `# X`), reviewed before today, with one `explain_back` card e1 (prompt "Explain RAG.", answer "Retrieve documents; add them to the prompt; generate.", explanation "See lesson X") in state `review`, due 2026-12-01T05:00Z; the clock at 2026-12-01T06:00:00Z. `ApiExplainGrader` scenarios use a Ktor `MockEngine`, a stored credential (URL `http://pc.tail1234.ts.net:8000`, token T) and `runTest` virtual time.

#### Scenario: A graded explanation is recorded with the tapped rating
- **WHEN** e1 is shown at 06:00:00Z, "Retrieval then generation" is typed, "Check" is sent at 06:00:20Z, the grader returns `Graded(2, 3, ["Documents go into the prompt"], "Mostly right.")`, and Good is sent at 06:00:40Z
- **THEN** after "Check" the state is grading and the grader was called once with card e1, text "Retrieval then generation", mode `typed` and a lowercase version-4 UUID R; the result state shows score 2, "Mostly right.", the missing point, e1's answer and suggested rating 3; `queued()` then holds one review with id R, rating 3, `reviewedAt` 06:00:40Z, `durationMs` 20 000, `answerMode` "typed" and `answerText` "Retrieval then generation"; `onReviewRecorded` was called once and the session is complete

#### Scenario: Edgar's tap wins over the suggestion
- **WHEN** e1 is answered and graded with suggested rating 3, and Again is sent
- **THEN** the queued review has rating 1 and the state is lesson X opened after card e1

#### Scenario: Spoken text is appended and marks the answer spoken
- **WHEN** `appendHeard` is called with ("", "retrieval"), ("retrieval ", " then generation "), ("a", "   "); and on e1 the heard texts "retrieval" and "then generation" arrive, the field is edited to "retrieval then generation!", and the card is checked, graded and rated Good; separately e1 is answered by typing only
- **THEN** `appendHeard` returns "retrieval", "retrieval then generation" and "a"; the grader got mode `spoken` and the queued review has `answerMode` "spoken" and `answerText` "retrieval then generation!"; the typed-only answer is queued with `answerMode` "typed"

#### Scenario: No grade falls back to self-rating
- **WHEN** e1 is checked with "Retrieval" and the grader returns `Unavailable`, and Hard is sent
- **THEN** the result state has no grade, shows e1's answer and `Strings.explainGradeUnavailable`; the queued review has the id R the grader was called with, rating 2 and `answerMode` "typed"

#### Scenario: A blank explanation asks for no grade
- **WHEN** e1 is checked with "   " typed and Good is sent
- **THEN** the grader was never called, the result state has no grade and no unavailable message, and the queued review has a version-4 UUID id, rating 3 and `answerText` null; and `GateRules.isRealAnswer` is false for it

#### Scenario: Ratings before the result are ignored
- **WHEN** e1 is shown and Good is sent; "x" is typed, "Check" is sent twice, and Good is sent while the grader has not answered
- **THEN** `queued()` is empty, the state is still grading, and the grader was called exactly once

#### Scenario: Rate myself stops waiting
- **WHEN** e1 is checked with "x" while the grader never answers, "Rate myself" is sent, then the grader's `Graded(3, 4, [], "Great.")` arrives for R, and Easy is sent
- **THEN** after "Rate myself" the result has no grade and shows `Strings.explainGradeUnavailable`; the late grade leaves the state unchanged; the queued review has id R and rating 4

#### Scenario: A grade for another answer is ignored
- **WHEN** e1 is checked (review id R) and a grade arrives for a different review id
- **THEN** the state is still grading

#### Scenario: The lesson can be read on the result
- **WHEN** e1 is graded, "Show lesson" is sent and the lesson closed
- **THEN** the state shows lesson X, then the same result as before, and `queued()` is empty

#### Scenario: The grade client asks and polls
- **WHEN** `ApiExplainGrader.grade` is called for review R, card e1, text "Retrieval", mode `spoken`, and the engine answers `POST /grades` with 202 `pending` and `GET /grades/R` with `pending`, `grading`, then 200 `done` with `score` 1, `suggested_rating` 2, `missing_points` `["generation"]`, `feedback` "Half there."
- **THEN** it returns `Graded(1, 2, ["generation"], "Half there.")`; the engine received one `POST http://pc.tail1234.ts.net:8000/grades` with `Authorization: Bearer T` and a JSON body with exactly `review_id` R, `card_id` e1, `answer_text` "Retrieval", `answer_mode` "spoken", then three `GET .../grades/R` at 1 000, 2 000 and 3 000 ms of virtual time

#### Scenario: The grade client gives up cleanly
- **WHEN** `ApiExplainGrader.grade` runs with `GET` always answering `pending`; with `POST /grades` answering 422, 409, 429, 401 or 500, or throwing a network error; with a `done` grade whose `suggested_rating` is 5; with a `failed` grade; with a 200 body that is not JSON; with no stored credentials; and with a text longer than 4 000 code points
- **THEN** the first returns `Unavailable` at 30 000 ms of virtual time and no request is sent after that; each POST failure returns `Unavailable` after exactly one request; the bad rating, the failed grade and the unreadable body return `Unavailable`; without credentials it returns `Unavailable` and no request is made; and a text of 3 999 `a` characters followed by `😀` and `b` is sent as the 3 999 `a` characters followed by `😀` (4 000 code points, the emoji intact)

#### Scenario: Recording with a given id
- **WHEN** `recordReview` is called for card e1 with `id` "3f2b8c1e-4d5a-4b6c-8d7e-9f0a1b2c3d4e"; then again with that id; then with id "not-a-uuid" and with an uppercase version-4 UUID
- **THEN** the first queues a review with that id; each later call throws `IllegalArgumentException` and `queued()` still holds one review

#### Scenario: Explain answers count like typed ones
- **WHEN** after the passed plan's gate there are explain-back answers on cards t1–t5 with `answerMode` "spoken", text "x" and `durationMs` 3 000, on t6–t10 with `durationMs` 2 999, and on t11–t15 with `answerMode` "spoken" and no text
- **THEN** the time left is 2 400 000 ms with `halvesTowardNext` 0 (the gate's 1 200 000 ms plus one top-up: only t1–t5 count)

#### Scenario: Choosing the speech mode
- **WHEN** `SpeechModes.choose` is called with (sdk 31, on-device true, Granted), (34, true, Requestable), (30, true, Granted), (34, false, Granted) and (34, true, Denied)
- **THEN** it returns `OnDevice`, `OnDevice`, `TypeOnly`, `TypeOnly` and `TypeOnly`

#### Scenario: Reopening during a pending grade starts the card again
- **WHEN** e1 is checked with "Retrieval" while the grader never answers, and a new `SessionController` on the same store opens
- **THEN** its first state is card e1 in the answering step with an empty field, `queued()` is empty, and a grade arriving for the first review id leaves that state unchanged

#### Scenario: The app's controllers ask the backend for grades
- **WHEN** `AppDependencies.create` is called with stored credentials (URL `http://pc.tail1234.ts.net:8000`, token T), the explain store's content, a `MockEngine` answering `POST /grades` with 202 `pending` and `GET /grades/{id}` with `done`, and in each of the daily session, a practice round and a redo round that shows e1 the text "Retrieval" is typed and "Check" sent
- **THEN** for each of the three controllers the engine received one `POST .../grades` with `Authorization: Bearer T`, `card_id` e1 and `answer_text` "Retrieval", and the controller's state shows the grade

#### Scenario: Explain cards are shown as explain cards
- **WHEN** the controller opens on the explain store
- **THEN** the first state is card e1 with kind `Explain` in its answering step with an empty field

#### Scenario: No audio capture code in the app
- **WHEN** `scripts/check_no_audio_capture.py` runs in the `Learn app APK` job on `learnApp/src/` with `learnApp/build.gradle.kts` and `gradle/libs.versions.toml`, and its tests run it on fixtures containing `MediaRecorder()`, `AudioRecord(`, `RecognizerIntent.EXTRA_AUDIO_SOURCE`, `EXTRA_AUDIO_INJECT_SOURCE`, `createSpeechRecognizer` (even in `AndroidSpeechInput.kt`), `SpeechRecognizer`, `RecognizerIntent`, `ACTION_VOICE_SEARCH_HANDS_FREE` or `ACTION_WEB_SEARCH` in another file, a build file naming Vosk, Whisper, PocketSphinx, Picovoice, Google Cloud Speech or Azure Speech, a missing folder and a missing build file; and on an `AndroidSpeechInput.kt` that uses only the on-device recognizer
- **THEN** it exits 0 for the repository and the on-device file, and 1 for each other fixture, naming the file, the line and the word or library

## MODIFIED Requirements

### Requirement: FR-18 Session screen
The app SHALL let Edgar do today's session on the phone, offline, from the local store (FR-10): first the plan's due reviews, then the new lesson, then that lesson's cards.

**Plan.** The first time the session is opened on a local date (device time zone), the app SHALL build today's session with `SessionBuilder.build(store snapshot, now, zone, LocalStore.sessionMaxReviews())` (FR-01) and store it as the day's `SessionPlan` — the date, the time it was built (`startedAt`), the review card ids, the new lesson id and the lesson card ids — in the local store's meta table under `session_plan`. Opening the session again the same day SHALL keep the stored plan and, unless the plan is completed, extend it with a fresh build: append the fresh build's review ids the plan does not hold; when the plan has no lesson, adopt the fresh build's lesson and its card ids; when the fresh build's lesson is the plan's lesson, append its card ids the plan does not hold; when it is another lesson, append no lesson card ids. Extending MUST NOT remove an id. A plan stored for another date, or one that cannot be decoded, SHALL be replaced by a new one.

**Answers.** An answer of a card counts when its review row is queued or synced (not rejected) and its `reviewedAt` is at or after the plan's `startedAt`. A card is *settled* when its latest counted answer has a rating of 2–4, when it has 3 counted answers, or when the local store no longer holds it. The plan's lesson counts as read when it is marked read or when the local store no longer holds it. A card whose latest counted answer is Again (1) and that has fewer than 3 counted answers SHALL be shown again at the end of its phase.

**Order.** Within the review phase and within the lesson-card phase, never-answered cards SHALL come first, multiple-choice cards before the others, each group interleaved by lesson (one card per lesson per round, lessons in the order of their first card in the plan, plan order inside a lesson), followed by the cards to be shown again, ordered by the time of their latest answer. The new lesson SHALL be shown, and marked read by Edgar, after every review card is settled and before any of its cards; a plan whose lesson has no cards today skips it.

**Cards.** A `recall` card (and any type other than `multiple_choice` and `explain_back`) SHALL show its prompt and a text field; its answer, explanation and the typed text SHALL be shown only after "Show answer", and only then the ratings Again, Hard, Good and Easy. A `multiple_choice` card SHALL show its options sorted by the unsigned 32-bit FNV-1a hash (offset basis `0x811c9dc5`, prime `0x01000193`, over UTF-8) of `"<card id>|<plan date>|<option>"`, ties in stored order; picking one SHALL grade it: the card's answer is rated Good (3), any other option Again (1); a `multiple_choice` card whose options are not a JSON array of at least two distinct strings including the answer SHALL be shown as a recall card, by one shared validity check used for both ordering and display. An `explain_back` card SHALL be shown, answered and recorded as FR-15 says. A pick outside the options step of an unanswered choice card SHALL be ignored. The times of answers are taken by `SessionController` from its injected clock when it receives Edgar's action; the UI supplies no time. Each answer to a recall or multiple-choice card SHALL be recorded once with `LocalStore.recordReview` with `reviewedAt` = the time of the rating (recall) or the pick (multiple choice), `durationMs` = the time from the card being shown to "Show answer" or the pick, clamped to 0–86 400 000, `answerMode` `typed` or `choice`, and `answerText` = the typed text (trimmed, NUL characters removed, at most 20 000 characters, null when blank) or the picked option; after each recorded review the app SHALL request a push-only sync (`SyncEngine.requestSync(pull = false)`). A card rated Again, or a multiple-choice card answered wrongly, SHALL open the card's lesson before the next card. "Show lesson" SHALL be offered only after the answer is shown, and closing it SHALL return to the same card state without recording anything. A card the store no longer holds when it is answered SHALL be skipped without an error.

**Progress and completion.** The session screen SHALL show the number of settled plan cards and the total, the phase, and today's review count (`reviewsDoneToday` of a fresh FR-01 build) next to the review limit. The session is *complete* when a plan exists for today, every plan review card and every plan lesson card is settled, and the lesson is marked read if the plan has lesson cards; a plan with no cards and no lesson is complete. Completion SHALL be monotonic: when a plan with at least one card or a lesson is first found complete, the app SHALL store it with `completedAtMs`; such a plan SHALL stay complete for its date whatever later happens to its review rows (for example a review rejected by the backend) and MUST NOT be extended. With no plan for today the session is not started and not complete. `SessionController.progressToday()` SHALL return this progress (null without a plan for today) for the daily gate (FR-05), reading the plan and its review rows together and storing `completedAtMs` like any other progress computation. A failure to read or write the local store MUST NOT leave the screen waiting: a pending answer or a loading screen SHALL turn into an error with a way to try again.

**Lessons.** A text lesson's `body_md` SHALL be rendered from Markdown — headings, paragraphs, strong and emphasis, inline code, fenced code blocks, ordered and bullet lists, pipe tables, block quotes, thematic breaks, links and autolinks. The app MUST NOT load a remote image from lesson Markdown and MUST NOT interpret raw HTML in it (it is shown as text). Every link SHALL be shown with its real target URL, and only `http` and `https` targets with a host and without whitespace, control characters or bidirectional control characters SHALL be openable (in the browser). The `Learn app APK` CI job SHALL fail when code under `learnApp/src/commonMain/` mentions `AsyncImage`, `coil`, `WebView`, `KamelImage`, `asyncPainterResource` or `decodeToImageBitmap`. Every new UI string SHALL come from `Strings` (NFR-04); buttons SHALL be at least 48 dp high, and the screens SHALL use the theme's colours in light and dark mode. These clauses — 48 dp touch targets, light and dark mode, a link button opening the browser, and the push-only sync actually running after an answer in the app — are UI wiring checked by hand on the CI APK; the scenarios below cover the logic behind them.

The scenarios use `SessionController` on the in-memory `LocalStore`, a test clock, zone `Europe/Vilnius` and a counting `onReviewRecorded` lambda, with the **standard store**: topic T; active lessons X and Y (created first, every card reviewed before today) and L (the new lesson, text body `# L\nRead me.`); review cards x1, x2 (lesson X) and y1 (lesson Y) in state `review`, due 2026-12-01T05:00Z, 05:30Z and 05:40Z; L's cards l1 (`recall`, prompt "What does RAG stand for?", answer "Retrieval-augmented generation", explanation "See lesson L") and l2 (id `00000000-0000-4000-8000-000000000012`, `multiple_choice`, options `["stdio", "HTTP+SSE", "gRPC"]`, answer "stdio"), both `new`, l1 created before l2; the clock at 2026-12-01T06:00:00Z. "Answered right" means a recall card revealed 5 s after it is shown and rated Good, or the correct option picked 5 s after it is shown; "close" means `CloseLesson`.

#### Scenario: Reviews, then the lesson, then its cards
- **WHEN** the controller opens on the standard store and every card is answered right as it is shown, and the lesson is marked read when it is shown
- **THEN** the states are, in order, card x1, y1, x2 (phase reviews), lesson L as the new lesson with its body, card l2 (choices) then l1 (phase lesson cards), then complete with `nothingToLearn` false; `queued()` holds five reviews for x1, y1, x2, l2, l1 in that order; and the stored `session_plan` holds review ids x1, x2, y1, lesson L and lesson card ids l1, l2

#### Scenario: Recall card records the typed answer
- **WHEN** card x1 is shown at 06:00:00Z, "retrieval augmented" is typed, "Show answer" is sent at 06:00:05.250Z and Good at 06:00:09Z
- **THEN** after "Show answer" the state shows the typed text, x1's answer and the rating buttons; after Good `queued()` holds one review of x1 with rating 3, `reviewedAt` 06:00:09Z, `durationMs` 5250, `answerMode` "typed", `answerText` "retrieval augmented" and `tooFast` false; x1's FSRS state equals `Fsrs.reviewCard` of its earlier state with rating 3 at 06:00:09Z; and `onReviewRecorded` was called once

#### Scenario: No rating before the answer is shown
- **WHEN** card x1 is shown and a Good rating is sent before "Show answer", and later "Show answer" is sent twice
- **THEN** the rating leaves the state unchanged, `queued()` is empty and `onReviewRecorded` was not called; the second "Show answer" leaves the revealed state and its `durationMs`-defining time unchanged

#### Scenario: A double tap records one answer
- **WHEN** card x1 is revealed and Good is sent twice without waiting; and, after the reviews are settled and lesson L is marked read, "stdio" is picked twice on card l2 without waiting
- **THEN** `queued()` holds exactly one review of x1 and the state then shows card y1; and exactly one review of l2, with the state graded and correct

#### Scenario: Answer text and duration are made safe to send
- **WHEN** `sanitizeAnswerText` is given `"  a\u0000b  "`, a 25 000-character string and `"   "`; and card x1 is revealed with nothing typed 25 hours after it was shown and rated Hard
- **THEN** it returns `"ab"`, the first 20 000 characters, and null; the queued review has `answerMode` "typed", `answerText` null and `durationMs` 86 400 000

#### Scenario: Multiple choice is graded
- **WHEN** card l2 is shown with the plan date 2026-12-01 and "stdio" is picked 4 s later; separately, on a fresh copy of the store, "gRPC" is picked
- **THEN** the shown options are `["HTTP+SSE", "stdio", "gRPC"]` both times (and `optionOrder` gives `["gRPC", "stdio", "HTTP+SSE"]` for the date 2026-12-02); the first pick queues a review with rating 3, `answerMode` "choice", `answerText` "stdio", `durationMs` 4000 and shows a graded state marked correct; the second queues rating 1 with `answerText` "gRPC" and shows a graded state marked wrong with "stdio" as the correct option

#### Scenario: Cards that cannot be multiple choice are shown as recall
- **WHEN** a `multiple_choice` card's stored options are `["only"]`, or do not contain its answer, or are not valid JSON, and a card has type `code`
- **THEN** each is shown as a recall card with its prompt, and revealing and rating it queues a review with `answerMode` "typed"

#### Scenario: Fast answers are recorded, not refused
- **WHEN** card x1 is revealed 2 s after it is shown and rated Good
- **THEN** the queued review has `tooFast` true and the next state shows card y1 (x1 is settled)

#### Scenario: Again brings the card back at the end of its phase, at most three times
- **WHEN** x1 is rated Again (and the lesson it opens is closed), y1 and x2 are answered right, then x1 is rated Again on its second and third showing (closing the lesson each time)
- **THEN** the cards are shown in the order x1, y1, x2, x1, x1; after x1's third answer and closing the lesson it opens, the state is lesson L as the new lesson; and the progress total stays 5 throughout

#### Scenario: A wrong answer opens the lesson behind it
- **WHEN** card x1 is rated Again; and separately, after the reviews are settled and lesson L is marked read, card l2 is answered with "gRPC" and Continue is sent
- **THEN** the state after Again is lesson X opened from that card, and after close it is card y1; for l2 the state after the pick is graded and wrong, and after Continue it is lesson L opened from that card

#### Scenario: The lesson can be opened only after answering
- **WHEN** card x1 is shown and "Show lesson" is sent; then "retrieval" is typed, the answer shown, "Show lesson" sent and the lesson closed
- **THEN** the first "Show lesson" leaves the state unchanged; the second shows lesson X; after close the state equals the revealed state before it, with "retrieval" as typed text, and `queued()` is empty

#### Scenario: The new lesson is read before its cards
- **WHEN** x1, y1 and x2 are answered right, a rating and a pick are sent while lesson L is shown, and then the lesson is marked read at 06:05:00Z
- **THEN** the rating and the pick change nothing and queue nothing; after marking read the stored `session_plan` has `lessonReadAtMs` for 2026-12-01T06:05:00Z and the state shows card l2

#### Scenario: Progress shows cards done and today's reviews against the limit
- **WHEN** the standard store also holds an active lesson Z, ordered after L, with five cards rated Easy at 2026-12-01T05:00Z through `recordReview` (due in days), the stored review limit is 20, the controller opens and x1 is answered right
- **THEN** right after opening the progress is 0 of 5 settled with phase reviews and 5 reviews today of 20; after x1 it is 1 of 5 and 6 reviews today of 20

#### Scenario: When the session is complete
- **WHEN** `SessionProgress.of` gets a plan started at 06:00Z with review cards a and b and lesson L with card c, L and its cards held by the store, and the answers: (1) none; (2) a Good, b Again, c Good, lesson read; (3) as (2) plus b Hard; (4) as (3) but the lesson not read; (5) a, c Good, lesson read and b Again three times; (6) as (3) but b's Hard answer rejected; (7) as (3) but b's Hard answer at 05:59Z; (8) as (4) but the store no longer holds lesson L; (9) as (6) with `completedAtMs` set on the plan
- **THEN** `isComplete` is false, false, true, false, true, false, false, true, true respectively

#### Scenario: Completion sticks for the day
- **WHEN** every card of the standard store is answered right and the lesson read (so the session completes at 06:01:00Z), then one queued review of x2 is marked rejected with `markRejected`, `replaceContent` adds an active review card w due today in lesson Y, and the controller opens again the same day
- **THEN** the stored plan has `completedAtMs` for 06:01:00Z right after the last answer; after the rejection and the reopening `progressToday()` reports `isComplete` true, the stored plan has no id of w, and the state is complete with `nothingToLearn` false

#### Scenario: A lesson removed by a sync is skipped
- **WHEN** x1, y1 and x2 are answered right and, before lesson L is marked read, `replaceContent` stores the standard content without L and its cards, and the controller opens again
- **THEN** the state is complete, `progressToday()` reports `isComplete` true and nothing is queued for L's cards

#### Scenario: Extending the plan keeps its own lesson
- **WHEN** a plan for today with lesson L and lesson card ids l1, l2 is stored, and the controller opens on a store whose fresh build picks L with an extra card l3; and separately on a store whose fresh build picks another lesson M with card m1
- **THEN** the first plan's lesson card ids are l1, l2, l3; the second plan keeps lesson L with lesson card ids l1, l2 and holds no id of M's cards

#### Scenario: Nothing to learn, and no session yet
- **WHEN** the store is empty, `progressToday()` is called, then the controller opens
- **THEN** `progressToday()` is null before opening; after opening the state is complete with `nothingToLearn` true and `progressToday()` reports `isComplete` true

#### Scenario: A session resumes where the answers say
- **WHEN** x1 is answered right and y1 rated Again (lesson closed), then a new controller on the same store opens; later all reviews are settled and the lesson marked read, and another new controller opens
- **THEN** the second controller's first state is card x2, followed by y1; the stored plan keeps the first `startedAt`; the third controller's first state is card l2, not the lesson

#### Scenario: A new day gets a new plan
- **WHEN** a plan dated 2026-12-01 is stored and the controller opens with the clock at 2026-12-02T06:00:00Z
- **THEN** the stored plan has date 2026-12-02, `startedAt` 2026-12-02T06:00:00Z and the ids of that day's build; and an undecodable `session_plan` value is replaced the same way

#### Scenario: Content that arrives later joins today's plan
- **WHEN** the controller opens on an empty store (complete, nothing to learn), then `replaceContent` stores the standard content and the controller opens again the same day; then x1 is answered right and the controller opens a third time
- **THEN** after the second opening the plan holds x1, x2, y1 and lesson L, the state shows card x1 and `progressToday()` reports `isComplete` false; after the third opening the plan still holds x1 and the state shows card y1

#### Scenario: A card removed by a sync is skipped
- **WHEN** card x1 is shown and revealed, `replaceContent` stores the standard content without x1, and Good is sent
- **THEN** `queued()` is empty, no error is shown, `onReviewRecorded` was not called, the state shows card x2 (with x1 gone from the store, lesson X's first held card x2 leads the round-robin) and x1 counts as settled

#### Scenario: A failed write keeps the card
- **WHEN** card x1 is revealed and the store's driver is closed before Good is sent
- **THEN** the state is still x1 revealed, not busy, with error `Strings.sessionSaveFailed`, and `onReviewRecorded` was not called

#### Scenario: The gate's read stamps completion
- **WHEN** a plan for today with review cards x1, x2 and y1 is stored, all three are answered Good through `LocalStore.recordReview` only, `progressToday()` is called, and then one of those reviews is marked rejected
- **THEN** the first call reports `isComplete` true and stores `completedAtMs`; after the rejection `progressToday()` still reports `isComplete` true

#### Scenario: Store failures offer to try again
- **WHEN** the store fails every read while the controller opens; separately, the store starts failing right after card x1's Good rating is written; separately, the review insert throws `IllegalArgumentException` while the store still holds x1
- **THEN** the first state is an error with `Strings.sessionLoadFailed`, and opening again once the store works shows card x1; in the second case the state is that error (not a busy card) and opening again shows card y1 with one review queued; in the third case the state is x1 revealed with `Strings.sessionSaveFailed` and `onReviewRecorded` was not called

#### Scenario: Markdown blocks
- **WHEN** `MarkdownParser.parse` is given ``"# Title\n\nSome **bold**, *em* and `x*y`.\n\n```python\nx = 1  # **not bold**\n```\n\n- a\n  - a1\n- b\n\n1. one\n2. two\n\n> quoted\n\n---\n\n| Status | Retry? |\n|---|:---:|\n| 429 | Yes |\n| 400 |\n"``; and separately ``"```\nx\n\n# not a heading"``
- **THEN** it returns, in order: a level-1 heading "Title"; a paragraph of `Text("Some ")`, `Strong("bold")`, `Text(", ")`, `Emphasis("em")`, `Text(" and ")`, `Code("x*y")`, `Text(".")`; a code block with language "python" and text `x = 1  # **not bold**`; a bullet list with items "a" (depth 0), "a1" (depth 1), "b" (depth 0); an ordered list "one", "two" starting at 1; a quote "quoted"; a thematic break; a table with header "Status", "Retry?" and rows ["429", "Yes"] and ["400", ""]; the second input is one code block with no language and text `x\n\n# not a heading` (an unclosed fence runs to the end)

#### Scenario: Links show their target; only web links open
- **WHEN** a paragraph is `"[docs](https://example.org/a) [bad](javascript:alert(1)) [file](file:///etc/passwd) [rel](/x) <https://x.org/p> [HTTP](HTTP://Example.org)"`
- **THEN** `links()` returns six links with targets `https://example.org/a`, `javascript:alert(1)`, `file:///etc/passwd`, `/x`, `https://x.org/p` and `HTTP://Example.org`, of which exactly the first, fifth and sixth are openable

#### Scenario: Look-alike link targets do not open
- **WHEN** the links' targets are `https://example.org/\u202Egnp.exe`, `https://example.org/a\u0007` and `<https://example.org/a b>` written as a link `[x](<https://example.org/a b>)`
- **THEN** each link is in `links()` with its exact target and none is openable

#### Scenario: Parsing stays linear
- **WHEN** `MarkdownParser.parse` is given 100 000 `*` characters, 100 000 `[` characters, 100 000 backticks, and 20 000 repetitions of `**a*_b_[c](`
- **THEN** each call returns within 2 seconds on the CI JVM and the result's text holds every input character except the markers of matched emphasis (for the first three inputs, exactly the input)

#### Scenario: No remote media code in the shared UI
- **WHEN** `scripts/check_no_remote_media.py` runs in the `Learn app APK` job on `learnApp/src/commonMain/`, and its tests run it on fixture folders containing `AsyncImage(`, `import coil3.compose.AsyncImage`, `WebView(` and on a missing folder
- **THEN** it exits 0 for the repository and 1 for each fixture, naming the file and the word

#### Scenario: Images and HTML are not interpreted
- **WHEN** the input holds `![diagram](https://evil.example/x.png)`, `<img src=x onerror=alert(1)>`, `<script>alert(1)</script>`, `\*not em\*` and `**unclosed`
- **THEN** the image is an `Image` inline with alt "diagram" and that target (not a link, not in `links()`); the two HTML snippets are `Text` with exactly their characters; the escaped text is `Text("*not em*")`; the unclosed strong is `Text("**unclosed")`

#### Scenario: Home card summary
- **WHEN** `sessionSummaryLines` is given a not-started summary with 3 reviews and lesson title "Context windows", an in-progress summary with 2 of 5 settled, and a complete summary
- **THEN** the lines contain `Strings.sessionSummaryNotStarted` with 3 and "Context windows"; `Strings.sessionSummaryInProgress` with 2 and 5; and `Strings.sessionSummaryDone`
