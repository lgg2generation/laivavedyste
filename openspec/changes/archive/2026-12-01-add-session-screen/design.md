# Design: add-session-screen

Builds on `add-app-store` (#5: `LocalStore`, `SessionBuilder`, `recordReview`, `meta`) and `add-app-sync` (#5b: `SyncEngine.requestSync(pull = false)`, `AppDependencies`, the screen enum in `App`). Learning rules come from the product design doc ("What learning research says works", "Daily learning loop", "Content types"): retrieval before re-reading, free recall by default and multiple choice as warm-up, reviews first then the new lesson then its cards, a wrong answer opens the lesson behind it, FSRS ratings Again/Hard/Good/Easy, reviews mixed across topics.

## 1. Module layout (added)

```
learnApp/src/commonMain/kotlin/lt/ekdev/learnunlock/
  domain/markdown/Markdown.kt        MdBlock, MdInline, MarkdownParser.parse, MdBlock.links() (pure)
  domain/session/SessionPlan.kt      SessionPlan (@Serializable), from / extendedWith / encode / decode
  domain/session/SessionProgress.kt  PhaseCard, SessionProgress.of, display order, isComplete
  domain/session/SessionMachine.kt   SessionState, SessionEvent, SessionEffect, reduce (pure)
  domain/session/Answers.kt          sanitizeAnswerText, optionOrder, MCQ grading, sessionSummaryLines
  session/SessionController.kt       runs the machine on LocalStore, StateFlows, progressToday()
  ui/markdown/MarkdownView.kt        LazyListScope.markdownItems(blocks) (thin)
  ui/session/SessionScreen.kt  RecallCardView.kt  ChoiceCardView.kt  LessonView.kt  SessionCompleteView.kt
  ui/HomeScreen.kt                   session card: summary lines + Start/Continue
  App.kt                             Screen.SESSION
  AppDependencies.kt                 builds SessionController (process scope, survives rotation)
```

Decisions live in `domain/` and are tested in `commonTest`; `SessionController` is tested on the in-memory store; the Compose files only draw state and send events.

## 2. The session plan — what "today's session" is

`SessionBuilder.build` answers "what is due now"; once a review is answered with Good it drops out of the next build, so the build alone cannot say "the session is done". The plan fixes the day's work:

```kotlin
@Serializable
data class SessionPlan(
    val date: String,                 // local date (ISO), device zone
    val startedAtMs: Long,            // when the plan was first built
    val reviewCardIds: List<String>,  // Session.reviews order (due, id)
    val lessonId: String?,            // Session.newLesson?.lessonId
    val lessonCardIds: List<String>,  // Session.newLesson?.cardIds
    val lessonReadAtMs: Long? = null,
    val completedAtMs: Long? = null,  // set once, when a non-empty plan first becomes complete (§3)
)
```

- **Created** by `SessionController.open()` when no plan is stored for today's local date (device zone): `SessionPlan.from(SessionBuilder.build(store.snapshot(), now, zone, store.sessionMaxReviews()), now)`, stored with `putMeta("session_plan", plan.encode())`. A stored plan for another date is replaced. An undecodable value is treated as no plan.
- **Extended** on every later `open()` the same day, unless the plan is completed (`completedAtMs` set, §3): `plan.extendedWith(freshBuild)` appends the fresh build's review ids that the plan does not hold (in the fresh build's order). Lesson: when the plan has no lesson it adopts the fresh build's lesson and its card ids; when the fresh build's lesson equals the plan's, it appends that lesson's card ids the plan does not hold; when they differ (content changed under the plan), it keeps the plan's lesson and appends no lesson card ids. It never removes an id. This closes the hole where the plan was built before the first sync (empty store → empty plan): content pulled later joins the plan when the session is opened again. The fresh build respects the review cap (FR-01 counts today's answers), so extension cannot push reviews past the cap except through the again-today group, which the plan already holds.
- **Not extended while a session is on screen** (a sync finishing mid-session changes nothing until the next `open()`); keeps the queue stable under Edgar's thumb.
- **Midnight:** a session left open past midnight keeps its plan until the next `open()`, which builds the new day's plan. Answers carry their own time, so FSRS and FR-01's day counts stay right; accepted edge.

**Why persisted, not rebuilt:** progress and completeness must survive process death and be readable by #7 without the screen. Rebuilding from FR-01 alone would make completion time-dependent: a new card rated Good is due again in 10 minutes and sits in `new_lesson.cards` until it graduates, so "nothing due" would mean waiting out learning steps. The plan plus answer rows gives a stable, replayable definition. One meta key, no schema change.

## 3. Progress and "session complete" (the #7 contract)

`SessionProgress.of(plan, cards: Map<String, PhaseCard>, lessonIds: Set<String>, answers: List<SnapshotReview>)`, where `PhaseCard(id, lessonId, isChoice)` comes from the snapshot's cards, `lessonIds` are the lessons the store holds (any status), and `answers` are the snapshot's review rows.

- **Counted answers of a card:** its review rows with `syncState` `queued` or `synced` (rejected rows never reached the server, as in FR-01) and `reviewedAt >= plan.startedAt`.
- **Store reads:** `SnapshotCard` gains `type`, `answer` and `optionsJson`, and `SnapshotReview` gains `rating`, `tooFast` and `answerMode` (store mapping only; `tooFast`/`answerMode` are unused here and added now for #7's FR-07 counting), so progress, the machine and #7 read everything from one `snapshot()` transaction. One shared function `choiceOptions(type, optionsJson, answer): List<String>?` (in `Answers.kt`) returns the options when the card is a valid multiple-choice card (`type` `multiple_choice`, JSON array of ≥ 2 distinct strings containing `answer`) and null otherwise; `PhaseCard.isChoice` and the machine's `CardKind` both come from it, so ordering and display can never disagree.
- **Settled card:** a card with ≥ 1 counted answer whose latest one (by `reviewedAt`, then review id) has rating ≥ 2 (Hard/Good/Easy); or with `MAX_ANSWERS_PER_CARD` = 3 counted answers whatever the ratings; or a card the store no longer holds (removed by a sync pull; it cannot be answered). Answers from another device count the same way.
- **Requeue:** a card whose latest counted answer is Again and that has fewer than 3 answers is *pending again*: it comes back at the end of its phase. Three answers bound the loop; FSRS already brings the card back sooner (Again → relearning step), so the third Again is left to the schedule.
- **Display order within a phase** (`orderPhase`): never-answered cards first, multiple choice before recall (warm-up), each group interleaved round-robin by lesson — lessons taken in the order of their first card in the plan order, one card per lesson per round, keeping plan order inside a lesson; then pending-again cards in the order of their latest answer time. Example: reviews A1, A2, A3 (lesson A) and B1 (lesson B), plan order A1, A2, A3, B1 → A1, B1, A2, A3. Interleaving only changes display order, never which cards are in the session.
- **Phases:** `REVIEWS` (plan review cards) → `LESSON` (when the plan has a lesson with ≥ 1 lesson card and `lessonReadAtMs` is null) → `LESSON_CARDS` → `COMPLETE`. `next()` returns the first unsettled review card in display order, else the lesson if unread, else the first unsettled lesson card, else nothing. A plan whose lesson has no cards today (FR-01 "One new lesson per day" after finishing it on another device) skips the lesson.
- **Lesson read:** `lessonReadAtMs` set, or the plan's lesson is no longer in the store (removed by a sync pull; it cannot be shown, so it is skipped like a removed card).
- **`isComplete`** = `completedAtMs` set ∨ (every plan review card settled ∧ (no lesson cards in the plan ∨ lesson read) ∧ every plan lesson card settled). A plan with no cards and no lesson is complete ("Nothing to learn today").
- **Completion is monotonic (orchestrator decision, 2026-12-01).** When the controller first computes `isComplete` for a plan with at least one card or a lesson, it stores the plan with `completedAtMs` = now. From then on that day the plan is complete whatever happens to its rows — a later server rejection of one of its reviews (which drops that answer from the counted ones) does not un-complete it — and `open()` no longer extends it, so cards pulled later wait for tomorrow (or for #7's top-ups). This keeps #7's gate from re-locking after it opened. An empty plan is not stamped, so content that arrives later still joins it (§2).
- **No plan for today → not started, not complete.** Whether an empty store (before the first ever sync) may pass the gate is #7's decision ("Left to #7"); this change only makes the state visible.
- Counts: `settledCount` / `totalCount` (distinct plan cards; requeues do not change the total), and per phase. `too_fast` answers settle like any other; what counts for the gate is #7 (FR-07).

`SessionController.progressToday(): SessionProgress?` (null when no plan for today) reads plan, cards and answers in one go; #7 calls it from the gate.

## 4. State machine (`SessionMachine`)

The machine is pure and its events carry the time; the UI never supplies times. The UI sends `SessionAction`s without time (`Type(text)`, `Reveal`, `Rate(rating)`, `Pick(option)`, `Continue`, `ShowLesson`, `CloseLesson`, `LessonRead`); the controller turns each into the matching `SessionEvent` stamped with its injected `Clock.now()` (§5). Tests drive the controller with a test clock, and the machine directly with explicit times.

```kotlin
sealed interface SessionState {
    data object Loading
    data class Lesson(val lessonId: String, val purpose: LessonPurpose /* NEW_LESSON | AFTER_CARD(cardId) | FROM_CARD(back: SessionState.Card) */)
    data class Card(val cardId: String, val phase: Phase, val kind: CardKind /* RECALL | CHOICE(options in display order) */,
                    val step: CardStep, val shownAt: Instant,
                    val busy: Boolean = false, val error: String? = null)
    data class Complete(val nothingToLearn: Boolean)
}
sealed interface CardStep {
    data class Prompt(val typed: String)          // recall, before reveal
    data class Revealed(val typed: String, val answeredAt: Instant) // recall, rating buttons shown
    data object Choosing                          // choice, options shown
    data class Graded(val picked: String, val correct: Boolean) // choice, after pick (already recorded)
}
sealed interface SessionEvent {   // every event carries `at: Instant` where time matters
    Type(text) · Reveal(at) · Rate(rating, at) · Pick(option, at) · Continue(at)
    ShowLesson · CloseLesson(at) · LessonRead(at)
    Recorded(progress, at) · RecordFailed · Next(progress, at)   // sent by the controller, never by the UI
}
sealed interface SessionEffect {
    RecordReview(cardId, rating, reviewedAt, durationMs, answerMode, answerText) · MarkLessonRead(lessonId, at)
}
fun reduce(state: SessionState, event: SessionEvent): Pair<SessionState, List<SessionEffect>>
```

Rules (each a scenario in the spec):

- **Recall:** `Prompt` → `Type` updates the text → `Reveal(at)` → `Revealed(typed, at)` showing the card's answer, explanation and the typed text → `Rate(r, at2)` emits `RecordReview(card, r, reviewedAt = at2, durationMs = at − shownAt, answerMode = "typed", answerText = sanitizeAnswerText(typed))`. `Rate` in `Prompt` and `Reveal` in `Revealed` are ignored (no effect, same state): you cannot rate before retrieving. An empty answer may be revealed ("I don't know" is an honest retrieval attempt); its `answerText` is null.
- **Multiple choice:** options shown in `optionOrder(cardId, options, date)`: options sorted by the 32-bit FNV-1a hash (offset basis `0x811c9dc5`, prime `0x01000193`, over UTF-8 bytes, compared unsigned) of `"$cardId|$date|$option"`, ties by original index. Specified exactly so tests can assert a fixed order and every platform agrees (no dependence on `String.hashCode` or `Random`'s algorithm); the answer is not always in the seed file's position and the order stays put across a resume the same day. Example: card `00000000-0000-4000-8000-000000000012`, date `2026-12-01`, options `stdio, HTTP+SSE, gRPC` → `HTTP+SSE, stdio, gRPC`. `Pick(o, at)` emits `RecordReview(card, if (o == answer) 3 else 1, at, at − shownAt, "choice", o)` and goes to `Graded`, which shows right/wrong, the correct option and the explanation. Mapping: **right → Good (3), wrong → Again (1)**; no self-rating, no Hard/Easy (decision: simple and documented; Edgar may ask for "right and fast → Easy" later). A card for which `choiceOptions` returns null is a recall card. `Pick` outside `Choosing` (in `Graded`, on a recall card, on a busy card) is ignored.
- **Other card types** (`explain_back`, `code`, `image_occlusion` can exist in the schema, not through the API) are shown as recall cards with their prompt and answer.
- **Duration:** from the card becoming current (`shownAt`, the time of the event that made it current) to the answer — `Reveal` for recall, `Pick` for choice; the rating tap is not timed. Clamped to 0..86 400 000 ms (the backend's `DurationMs` bound, so no 422). `recordReview` sets `too_fast` for < 3000 ms as before.
- **Answer text:** `sanitizeAnswerText` trims, removes NUL characters (the backend rejects them with 422, which would make the review `rejected`), caps at 20 000 characters (`MAX_CARD_TEXT`), and returns null when blank. Typed answers are data (SEC-01): stored and sent, never interpreted.
- **A wrong answer opens the lesson behind it:** `Rate(1)` on a recall card → after the record effect the state is `Lesson(card.lessonId, AFTER_CARD)`; for choice, `Continue` from a wrong `Graded` → `Lesson(…, AFTER_CARD)`. `CloseLesson` → the controller sends `Next`. If the card's lesson is missing, the detour is skipped.
- **"Show lesson" from a card:** only in `Revealed` and `Graded` (retrieval first, never before answering). → `Lesson(lessonId, FROM_CARD(cardId, back = the card state))`; `CloseLesson` returns to exactly that card state (typed text, rating buttons) and records nothing.
- **New lesson:** `Lesson(lessonId, NEW_LESSON)` with a "I've read it — start the cards" button → `LessonRead(at)` emits `MarkLessonRead`. No minimum reading time here (#7's anti-gaming can add one; the reading time is derivable from `lessonReadAtMs` vs the time the lesson state was entered if needed).
- **Effects and the controller's replies:** `Rate`/`Pick` return the same card with `busy = true` plus the `RecordReview` effect. When the store write succeeds the controller re-reads progress and sends `Recorded(progress, at)`: a recall card rated Again → `Lesson(AFTER_CARD)`; another recall rating → the next item; a choice card → `Graded(picked, correct)`; there `Continue` → `Lesson(AFTER_CARD)` if wrong, else the controller sends `Next`. A failed write → `RecordFailed`.
- **Next item:** after `Recorded` (recall, not Again), `Continue` on a right `Graded`, `CloseLesson` of an `AFTER_CARD` detour, `LessonRead` and `open()`, the controller re-reads progress from the store and sends `Next(progress, at)`; the machine maps `progress.next()` to `Card` (step `Prompt("")` or `Choosing`, `shownAt = at`), `Lesson(NEW_LESSON)` or `Complete`. The machine never decides order itself — §3 does, from stored rows, so a resumed session continues exactly where the rows say.

## 5. Controller (`session/SessionController.kt`)

`SessionController(store, clock, zone, scope, onReviewRecorded: () -> Unit)`; in the app `onReviewRecorded = { engine.requestSync(pull = false) }`. Built once in `AppDependencies.create` (process scope), so rotation does not lose a revealed card; process death loses only the current card's transient step (it reappears unanswered).

- `send(action: SessionAction)` — the UI's only entry point; the controller stamps `clock.now()` and reduces.
- `state: StateFlow<SessionState>`; `summary: StateFlow<SessionSummary>` (not started with N reviews and the lesson title / in progress n of m / complete) for the home card; actions are serialised through a `Mutex`. While a `RecordReview` effect runs the card state has `busy = true`, and the machine ignores `Rate`, `Pick` and `Reveal` on a busy card, so a double tap records one review; when the next card appears its `shownAt` is the time of `Next`, so a stray tap cannot answer it in 0 ms without being visible as `too_fast`.
- `open()`: create or extend the plan (§2), store it, compute progress, `Next`. Also refreshes `summary`. On reopen the item on screen is kept when it is still next, or when it is an answered choice card or a detour waiting for Continue/close; never a card waiting for its write.
- After every progress computation: if `isComplete`, the plan is non-empty and `completedAtMs` is null, store the plan with `completedAtMs` = now (§3).
- Effects: `RecordReview` → `store.recordReview(...)` then `onReviewRecorded()` (once per review); `IllegalArgumentException` while the store no longer holds the card (removed by a pull; checked with `store.card(id) == null`) → the card counts as settled (§3) and the flow moves on with no error shown, while the same exception for a held card is a failed write; any other exception (except cancellation) → `RecordFailed`: the state stays on the card (same step, `busy = false`, `error = Strings.sessionSaveFailed`) so the answer can be given again, and nothing is pushed. Exception text is never shown. `MarkLessonRead` → plan with `lessonReadAtMs`, stored.
- Progress header: `settledCount + 1` of `totalCount` for the current card, phase name, and "Reviews today: d of cap" where `d` = `SessionBuilder.build(...).reviewsDoneToday` recomputed after each answer and `cap` = `store.sessionMaxReviews()` (FR-01's own count, so the screen and the home sync card agree).
- `progressToday()` for #7 (§3): under the controller's mutex it reads the plan and its rows in one store transaction (`LocalStore.snapshotWithMeta`) and runs the same completion stamping as every other progress computation (the session screen and the home summary), so a plan found complete by the gate is stamped before any later rejection can un-complete it.
- **Store failures never freeze the screen:** once `recordReview` has succeeded the flow ends in `Recorded`/`Next`; if a later read fails, or `open()` fails, a spinner or a card waiting for its write becomes `SessionState.Failed(Strings.sessionLoadFailed)` with a "Try again" button that calls `open()` (answers already stored count, so nothing is asked twice).

## 6. Markdown

**Choice: an own minimal parser + renderer, no library.** Candidates:

| Option | For | Against |
|---|---|---|
| `com.mikepenz:multiplatform-markdown-renderer` | Full CommonMark/GFM, maintained | Current releases are built for much newer Kotlin/Compose (Kotlin 2.4 stdlib in 0.45); the last release that supports Compose MP 1.7 / Kotlin 2.0.21 could not be verified from this sandbox (no Gradle, no web fetch). Links render as their text only; image loading is pluggable but HTML/link policy would need overriding — the safety rules below become configuration of someone else's code |
| `org.jetbrains:markdown` parser + own Compose renderer | Real parser | Same version-compatibility uncertainty; AST walking code is about as long as the subset parser |
| **Own subset parser (chosen)** | No dependency risk on CI-only verification; the safety rules are the code; content is ours (seed, validated pipeline drafts) | Only a subset; unusual syntax degrades to plain text |

The subset is what `backend/seed/phase1` and #9's drafts use. Unknown constructs fall back to plain text, never to interpretation, so the failure mode is "looks plain", not "does something".

**Parser** `MarkdownParser.parse(md: String): List<MdBlock>` (line-based, linear time; bodies are ≤ 200 000 chars):

- Blocks: ATX headings `#`–`######` followed by a space; paragraphs (consecutive non-blank lines joined with a space); fenced code ``` or `~~~` with optional info string (first word = language), content verbatim, an unclosed fence runs to the end; bullet (`-`, `*`, `+`) and ordered (`N.`) lists, nesting by indentation (2+ spaces per level, depth ≤ 3), continuation lines join the item; GFM pipe tables (header row, `---` separator row with optional `:`, body rows; cells are inline-parsed; a row with too few cells is padded with empty cells); block quotes `>` (one level, inline content); thematic break `---`/`***`/`___` on its own line; blank lines separate blocks.
- Inlines: `**strong**`/`__strong__`, `*em*`/`_em_` (no intraword `_`), `` `code` `` (content literal), `[text](target)` links (targets may contain balanced parentheses, or be written `<target>` with spaces), `<https://…>` autolinks, `![alt](target)` images, backslash escapes of ASCII punctuation. Unmatched delimiters stay literal.
- `MdInline`: `Text`, `Strong(children)`, `Emphasis(children)`, `Code(text)`, `Link(children, target, openable)`, `Image(alt, target)`. `openable` = the target parses as `http`/`https` (case-insensitive) with a non-empty host and contains no whitespace, no control character (U+0000–U+001F, U+007F–U+009F) and no bidirectional control (U+200E, U+200F, U+202A–U+202E, U+2066–U+2069), so the label Edgar reads is the URL that opens; `javascript:`, `data:`, `file:`, `intent:`, relative and malformed targets are not openable.
- **Raw HTML** (`<script>`, `<img …>`, comments) is never interpreted: it stays `Text` with the literal characters.
- **Images are never loaded:** `Image` renders as text — `Strings.markdownImageNotLoaded` + alt + target — and the renderer has no image-loading code or dependency (FR-18; #9's design §7 forbids images in drafts, this is the second fence). #8's image viewer may change this deliberately.
- `MdBlock.links(): List<MdInline.Link>` — every link in a block, in order.
- **Linear time:** no backtracking regexes; delimiter matching scans forward once per run with a stack, so pathological input (100 000 `*`, `[` or `` ` `` characters) stays fast — a test bounds it (2 s on the CI JVM, generous so it never flakes yet catches quadratic blow-ups).

**Renderer** (`ui/markdown/MarkdownView.kt`): `fun LazyListScope.markdownItems(blocks: List<MdBlock>)` adds one item per block (plus one per link button), so `LessonView` is the single `LazyColumn` holding title, body and buttons — no nested scrolling lists; `Text(AnnotatedString)` per block with Material typography (headings `titleLarge`…`titleSmall`, body `bodyLarge`); code blocks monospace on `surfaceVariant`, horizontally scrollable, not wrapped; tables inside `horizontalScroll` with fixed cell widths (each column `widthIn(min = 96.dp, max = 240.dp)`, measured per column so rows line up; weights cannot be used in an unbounded scroll) and dividers; quotes with a left bar; all colours from `MaterialTheme.colorScheme` (dark mode). **Links:** link text is underlined in the paragraph but not itself clickable (an inline span cannot meet 48 dp); under each block that has links, one full-width button per link (`heightIn(min = 48.dp)`) labelled with the **full target URL** — the real target, not the link text. Openable links call `LocalUriHandler.openUri(target)` (the browser); non-openable targets are shown as plain text with no button. No WebView anywhere.

**CI guard:** `scripts/check_no_remote_media.py` (stdlib, tests in `scripts/tests/test_check_no_remote_media.py`, a step in the `Learn app APK` job after the UI-literals check) fails when any file under `learnApp/src/commonMain/` mentions `AsyncImage`, `coil` (case-insensitive, as an identifier or import), `WebView`, `KamelImage`, `asyncPainterResource` or `decodeToImageBitmap`, or the folder is missing. #8 adds its player and viewer in `androidMain` or deliberately changes the guard.

## 7. Screens

- **Home:** the "Today's session" card shows `sessionSummaryLines(summary)` and a button: "Start session" (no plan today), "Continue session" (in progress), "Review today's session" (complete → shows the complete view). Replaces `todaySessionPlaceholder` (removed from `Strings` and `Strings.all`).
- **Session screen:** top bar with "Home" (back; the session resumes on return) and the progress header (`LinearProgressIndicator` of settled/total, "Card n of m", phase name, "Reviews today: d of cap"). Body by state:
  - Recall `Prompt`: prompt, multi-line `OutlinedTextField` (hint "Type your answer"), "Show answer". `Revealed`: prompt, "Your answer" + typed text (or "No answer typed"), "Answer" + card answer, "Why" + explanation if any, "Show lesson", and four rating buttons Again / Hard / Good / Easy in one row, each ≥ 48 dp high, equal width.
  - Choice `Choosing`: prompt and full-width option buttons (≥ 48 dp). `Graded`: picked option marked right or wrong, correct option marked, explanation, "Show lesson", "Continue".
  - Lesson: title, Markdown body (text lessons) or the URL as a link button (link/YouTube/image lessons until #8), and "I've read it — start the cards" (new lesson) or "Back to the cards" (detour).
  - Complete: "Session complete" (or "Nothing to learn today"), counts, "Home".
- Strings (all in `Strings.kt` and `Strings.all`; English; ASCII — "I've read it - start the cards" with a hyphen, since `StringsTest` requires printable ASCII): `sessionStart`, `sessionContinue`, `sessionReview`, `sessionHome`, `sessionPhaseReviews`, `sessionPhaseLesson`, `sessionPhaseLessonCards`, `sessionCardOf`, `sessionReviewsToday`, `sessionTypeHint`, `sessionShowAnswer`, `sessionYourAnswer`, `sessionNoAnswerTyped`, `sessionAnswer`, `sessionWhy`, `rateAgain`, `rateHard`, `rateGood`, `rateEasy`, `sessionCorrect`, `sessionIncorrect`, `sessionShowLesson`, `sessionContinueButton`, `sessionLessonRead`, `sessionBackToCards`, `sessionComplete`, `sessionNothingToLearn`, `sessionSaveFailed`, `sessionSummaryNotStarted`, `sessionSummaryInProgress`, `sessionSummaryDone`, `markdownImageNotLoaded`. Numbers are separate list items or appended outside the constant (as #5b's status lines), so no template sits in a `Text(...)` literal.

## 8. Tests

| Seam | Where | Runs |
|---|---|---|
| `MarkdownParser`, `links()` | `commonTest/.../domain/markdown/MarkdownParserTest.kt` | CI `Learn app APK` |
| `check_no_remote_media.py` | `scripts/tests/test_check_no_remote_media.py`; the script on the repository in the job | CI `Learn app APK` (pytest step) |
| `SessionPlan`, `SessionProgress` | `commonTest/.../domain/session/SessionPlanTest.kt`, `SessionProgressTest.kt` | CI |
| `SessionMachine`, `sanitizeAnswerText`, `optionOrder`, `sessionSummaryLines` | `commonTest/.../domain/session/SessionMachineTest.kt`, `AnswersTest.kt` | CI |
| `SessionController` | `commonTest/.../session/SessionControllerTest.kt` (in-memory store, test clock, counting lambda) | CI |
| Strings | existing `StringsTest` (extended list) and `check_ui_literals.py` | CI |

## 9. Size

Seven feature tasks, comparable to #5b; no split planned. **Split trigger:** if task 6 is not green after 4 CI rounds, land tasks 1–2 (Markdown parser, view and guard) as `add-markdown-view` (note it under "Changes during implementation", add a backlog row) and continue tasks 3–7 in a new change.

## Decisions (orchestrator, 2026-12-01; Edgar may revert)

1. **Multiple choice ratings:** right → Good, wrong → Again (no Easy for fast right answers). Alternative: right in < 5 s → Easy.
2. **Requeue bound:** Again requeues to the end of the phase, at most 3 answers per card per session. Alternative: no requeue (FSRS alone brings it back), or requeue until not Again.
3. **Own Markdown subset** instead of a library (§6).
4. **Interleaving and warm-up apply to both phases** (choice cards first, then recall; reviews round-robin by lesson).
5. **Completion is monotonic** (§3): a completed non-empty plan stays complete for the day and is not extended.

## Left to #7

- **Empty store before the first sync:** opening the session then yields an empty plan → "Nothing to learn today" → complete. #7 should probably not let that pass the gate (e.g. require a stored `last_sync_at` or a non-empty content table); this change only records the state.
