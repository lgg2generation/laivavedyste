# Change: add-session-screen

## Why

After #5 `add-app-store` and #5b `add-app-sync` the phone holds lessons, cards and their FSRS state, builds today's session offline (FR-01) and sends answers to the backend (FR-19), but nothing lets Edgar actually learn: the home screen still shows a placeholder. The daily gate (#7) needs a session that can be done and a precise, persisted meaning of "done". This change adds the session screen: due reviews first (interleaved, recall by default, multiple choice as warm-up), then the new lesson rendered from Markdown, then its cards; each answer is recorded with `LocalStore.recordReview` and pushed with a push-only sync; a wrong answer opens the lesson behind the card; progress is shown; and "session complete" is defined as a pure function #7 can gate on, monotonic for the day so the gate never re-locks.

## What changes

- **Session plan and progress (`domain/session/`, pure):** `SessionPlan` — the day's card list taken from `SessionBuilder.build` the first time the session is opened on a local date, stored as JSON in the store's `meta` table (key `session_plan`), extended (never shrunk) by later builds the same day, with the time the new lesson was read. `SessionProgress.of(plan, cards, lessonIds, answers)` — which cards are settled (a removed lesson counts as read), what comes next (display order: multiple choice first, reviews interleaved by lesson, Again requeued at the end of its phase, at most 3 answers per card), counts, and `isComplete`; once a non-empty plan is complete it is stamped `completedAtMs`, stays complete that day and is no longer extended (orchestrator decision; `design.md` §2–§3).
- **Session state machine (`domain/session/SessionMachine.kt`, pure):** per-card steps — recall: type → reveal → self-rate Again/Hard/Good/Easy; multiple choice: pick → auto-grade (wrong → Again, right → Good) → continue; "Show lesson" after the answer is revealed; a wrong answer opens the card's lesson; the new lesson must be marked read before its cards. Events carry the time, stamped by the controller from its injected clock (the UI sends time-free actions); the machine emits effects (`RecordReview`, `MarkLessonRead`) and never does I/O (`design.md` §4).
- **`session/SessionController.kt`:** runs the machine against `LocalStore` (records each answer with `duration_ms`, `answer_mode`, `answer_text`), calls `SyncEngine.requestSync(pull = false)` after each recorded review, stores the plan, rebuilds progress from the store after each answer, and exposes `StateFlow`s for the session screen and the home card; `progressToday()` is the seam #7 gates on (`design.md` §5).
- **Markdown (`domain/markdown/` pure parser + `ui/markdown/` thin renderer):** an own minimal parser for the subset the seed and the news pipeline produce (headings, paragraphs, emphasis, inline code, fenced code, lists, pipe tables, block quotes, rules, links, autolinks). No remote image is ever loaded, raw HTML is shown as text, every link shows its real target, and only `http`/`https` links open (in the browser). No new dependency. A stdlib CI guard (`scripts/check_no_remote_media.py`) fails the build when `learnApp/src/commonMain/` mentions `AsyncImage`, `coil`, `WebView`, `KamelImage`, `asyncPainterResource` or `decodeToImageBitmap` (`design.md` §6).
- **Store additions:** `SnapshotCard` gains `type`, `answer` and `optionsJson`, and `SnapshotReview` gains `rating`, `tooFast` and `answerMode` (progress and the machine read one `snapshot()`; `tooFast`/`answerMode` are for #7's FR-07 counting); `LocalStore.lesson(id)`; no schema change. One shared `choiceOptions(type, optionsJson, answer)` decides whether a card is a valid multiple-choice card for both ordering and display.
- **UI:** `ui/session/` session screen (card views, lesson view, complete view, progress bar), the home "Today's session" card shows the plan's state with Start / Continue, `Screen.SESSION` in `App`. New strings in `Strings.kt`; touch targets ≥ 48 dp; dark mode.

## Dependencies

Backlog #5b `add-app-sync` (Done) and through it #5 `add-app-store` (`LocalStore.recordReview`, `SessionBuilder`, `meta`), #4 (seed Markdown the renderer must handle) and #9 (pipeline drafts: `https` links only, no images; its design §7 leaves Markdown sanitising to the app, "#6"). Backlog #7 `add-daily-gate-blocker`, #8 and #9c build on this change.

## Requirement IDs

- FR-18 Session screen: lessons render, cards are answered and rated, progress is shown — `specs/app/spec.md` (ADDED).
- NFR-04 App UI in English — unchanged text; the new strings follow it (checked by the existing `StringsTest` and `check_ui_literals.py`).

FR-01, FR-10 and FR-19 are used as they are: adding `rating` to `SnapshotReview` and a `lesson(id)` reader changes no specified behaviour.

## Test seams

- **Pure Kotlin functions** (`commonTest`, JVM via `./gradlew :learnApp:testDebugUnitTest`): `MarkdownParser.parse(md)` and `MdBlock.links()`; `SessionPlan.from(session, now)`, `SessionPlan.extendedWith(session)`, `SessionPlan.encode()`/`decode()`; `SessionProgress.of(plan, cards, answers)`; `SessionMachine.reduce(state, event)`; `sanitizeAnswerText`; `choiceOptions(type, optionsJson, answer)`; `optionOrder(cardId, options, date)` (FNV-1a order, fixed expected values); `sessionSummaryLines(summary)`.
- **Controller over a repository:** `SessionController` on #5's in-memory `LocalStore` (`inMemoryDriver()`), an injected `Clock` (a mutable test clock), zone `Europe/Vilnius`, and a counting `onReviewRecorded` lambda in place of `SyncEngine.requestSync(pull = false)`. UI actions go through `send(action)` and the controller stamps the clock's time. Observed: `state` values, the store's `queued()` rows and `card()` FSRS state, the stored `session_plan` meta value, the lambda's call count.
- **Script** `scripts/check_no_remote_media.py` (stdlib), tested with `python3 -m pytest scripts/tests` and run on the repository by the `Learn app APK` job.
- **By hand on the CI APK** (`Learn app APK` artifact): the Compose wiring — Start/Continue on the home card, typing and the soft keyboard, the four rating buttons and option buttons (≥ 48 dp), Markdown look of seed lesson 09 (table) and 02 (code block), link buttons opening the browser, dark mode, leaving and resuming a session, the push-only sync after an answer (home "Waiting to sync" drops back to 0 when online). Listed in task 7's commit message.

## Out of scope

- The gate, what counts toward it (too-fast answers, multiple choice at half, the 70 % Easy warning), top-ups and emergency unlocks (#7). This change records `too_fast` (as #5 already does) and defines `isComplete`; it gates nothing.
- YouTube player, image viewer, share intent (#8): non-text lessons show their title and their URL as a link button. Syntax highlighting and Mermaid in code blocks. Spoken answers and explain-it-back (#10); `answer_mode` here is `typed` or `choice`.
- Inbox screen (#9c), stats and streaks. Background sync or reminders.
- Editing cards or lessons from the app; undoing a rating.
- Laivavedys untouched.

## Changes during implementation

- Task 1: the scenario "Parsing stays linear" said the result's text holds every input character; the fourth input (`**a*_b_[c](` repeated) contains matched emphasis (`_b_`) whose markers are markup, so the scenario now says "every input character except the markers of matched emphasis (for the first three inputs, exactly the input)". To keep the pathological inputs as text, a backtick or tilde run longer than 32 is not a code fence and a `-`/`*`/`_` run longer than 200 is not a thematic break; link destinations and autolinks longer than 2048 characters stay text; emphasis and links nest at most 16 deep (deeper content is kept as plain text). Openable links additionally refuse zero-width and invisible formatting characters (U+200B–U+200D, U+2060, U+FEFF).
- Task 2: link labels and image targets are shown through `visibleTarget`, which writes control, bidirectional-control and invisible characters as `\uXXXX`, so a shown target cannot be visually reordered (the look-alike targets of the spec are never openable anyway).
- Task 5: the machine's shapes are refined from design §4 without changing behaviour: card and lesson states carry the content the screen shows (`CardInfo`, `LessonInfo`, resolved by the controller, since the pure machine cannot read the store); `Next` carries the resolved item instead of the whole progress (the progress header is a separate controller flow); `busy` is derived from a `PendingAnswer` that remembers the rating (and the picked option) until `Recorded`; `ShowLesson` carries the card's lesson; and the places where the design says "the controller sends `Next`" are an explicit `RequestNext` effect.
- Task 6: the scenario "A card removed by a sync is skipped" expected card y1 next; by the order rule of design §3 (lessons in the order of their first card, computed over the cards the store holds) the next card is x2, because the removed x1's lesson can no longer be known. The scenario now expects x2.
- Review fixes (code and security review, no Blocking):
  - `progressToday()` and the home summary run the same `completedAtMs` stamping as the session screen, under the controller's mutex, reading the plan and its rows in one transaction (new `LocalStore.snapshotWithMeta`). New scenario "The gate's read stamps completion".
  - Store failures no longer freeze the screen: a failed `open()` or a failure after an answer was written turns a spinner or busy card into `SessionState.Failed` (`Strings.sessionLoadFailed`, "Try again" → `open()`); a busy card is never kept on reopen. An `IllegalArgumentException` from `recordReview` counts as "card removed" only when `store.card(id)` is null, else it is a failed write. New scenario "Store failures offer to try again". New strings `sessionLoadFailed`, `sessionRetry`.
  - Tables: at most 32 columns (a wider header row is a paragraph) and a table ends at a line without `|`; "Parsing stays linear" also covers a 3 300-column header with 5 000 rows, a 32-column table with 5 000 rows, and counts unmatched `*`/`_`.
  - Hidden characters (refused for opening and escaped in labels) now also include every Unicode format (Cf) and control (Cc) character, any surrogate (non-BMP) character and the Hangul fillers U+115F, U+1160, U+3164, U+FFA0; the look-alike test adds U+061C, the tag character U+E0041 and U+3164.
  - Openable links also refuse `@` or `\` in the authority and non-ASCII hosts; the bare link-destination scan stops at `[`/`]`; picked options go through `sanitizeAnswerText`; the media guard also refuses `KamelImage`, `asyncPainterResource` and `decodeToImageBitmap`; an answered choice card (Graded) stays on screen when the session is reopened, so a wrong answer's lesson detour is not lost; the lesson button's padding sits outside its 48 dp height.
  - The parser test file had a raw U+202E/U+200B in its source; all its non-ASCII characters are now `\u` escapes.
- The FNV-1a option orders in "Multiple choice is graded" were recomputed with a stdlib script before task 5 and match the spec (2026-12-01: HTTP+SSE, stdio, gRPC; 2026-12-02: gRPC, stdio, HTTP+SSE).

**Approved:** auto (spec-reviewer Ready), 2026-12-01
