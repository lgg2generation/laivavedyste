## ADDED Requirements

### Requirement: FR-18 Session screen
The app SHALL let Edgar do today's session on the phone, offline, from the local store (FR-10): first the plan's due reviews, then the new lesson, then that lesson's cards.

**Plan.** The first time the session is opened on a local date (device time zone), the app SHALL build today's session with `SessionBuilder.build(store snapshot, now, zone, LocalStore.sessionMaxReviews())` (FR-01) and store it as the day's `SessionPlan` — the date, the time it was built (`startedAt`), the review card ids, the new lesson id and the lesson card ids — in the local store's meta table under `session_plan`. Opening the session again the same day SHALL keep the stored plan and append the ids of a fresh build that the plan does not hold (adopting the fresh build's lesson only when the plan has none); it MUST NOT remove an id. A plan stored for another date, or one that cannot be decoded, SHALL be replaced by a new one.

**Answers.** An answer of a card counts when its review row is queued or synced (not rejected) and its `reviewedAt` is at or after the plan's `startedAt`. A card is *settled* when its latest counted answer has a rating of 2–4, when it has 3 counted answers, or when the local store no longer holds it. A card whose latest counted answer is Again (1) and that has fewer than 3 counted answers SHALL be shown again at the end of its phase.

**Order.** Within the review phase and within the lesson-card phase, never-answered cards SHALL come first, multiple-choice cards before the others, each group interleaved by lesson (one card per lesson per round, lessons in the order of their first card in the plan, plan order inside a lesson), followed by the cards to be shown again, ordered by the time of their latest answer. The new lesson SHALL be shown, and marked read by Edgar, after every review card is settled and before any of its cards; a plan whose lesson has no cards today skips it.

**Cards.** A `recall` card (and any type other than `multiple_choice`) SHALL show its prompt and a text field; its answer, explanation and the typed text SHALL be shown only after "Show answer", and only then the ratings Again, Hard, Good and Easy. A `multiple_choice` card SHALL show its options in an order that depends only on the card id and the plan date; picking one SHALL grade it: the card's answer is rated Good (3), any other option Again (1); a `multiple_choice` card whose options do not hold at least two strings including the answer SHALL be shown as a recall card. Each answer SHALL be recorded once with `LocalStore.recordReview` with `reviewedAt` = the time of the rating (recall) or the pick (multiple choice), `durationMs` = the time from the card being shown to "Show answer" or the pick, clamped to 0–86 400 000, `answerMode` `typed` or `choice`, and `answerText` = the typed text (trimmed, NUL characters removed, at most 20 000 characters, null when blank) or the picked option; after each recorded review the app SHALL request a push-only sync (`SyncEngine.requestSync(pull = false)`). A card rated Again, or a multiple-choice card answered wrongly, SHALL open the card's lesson before the next card. "Show lesson" SHALL be offered only after the answer is shown, and closing it SHALL return to the same card state without recording anything. A card the store no longer holds when it is answered SHALL be skipped without an error.

**Progress and completion.** The session screen SHALL show the number of settled plan cards and the total, the phase, and today's review count (`reviewsDoneToday` of a fresh FR-01 build) next to the review limit. The session is *complete* when a plan exists for today, every plan review card and every plan lesson card is settled, and the lesson is marked read if the plan has lesson cards; a plan with no cards and no lesson is complete. With no plan for today the session is not started and not complete. `SessionController.progressToday()` SHALL return this progress (null without a plan for today) for the daily gate (FR-05).

**Lessons.** A text lesson's `body_md` SHALL be rendered from Markdown — headings, paragraphs, strong and emphasis, inline code, fenced code blocks, ordered and bullet lists, pipe tables, block quotes, thematic breaks, links and autolinks. The app MUST NOT load a remote image from lesson Markdown and MUST NOT interpret raw HTML in it (it is shown as text). Every link SHALL be shown with its real target URL, and only `http` and `https` targets with a host SHALL be openable (in the browser). Every new UI string SHALL come from `Strings` (NFR-04); buttons SHALL be at least 48 dp high, and the screens SHALL use the theme's colours in light and dark mode.

The scenarios use `SessionController` on the in-memory `LocalStore`, a test clock, zone `Europe/Vilnius` and a counting `onReviewRecorded` lambda, with the **standard store**: topic T; active lessons X and Y (created first, every card reviewed before today) and L (the new lesson, text body `# L\nRead me.`); review cards x1, x2 (lesson X) and y1 (lesson Y) in state `review`, due 2026-12-01T05:00Z, 05:30Z and 05:40Z; L's cards l1 (`recall`, prompt "What does RAG stand for?", answer "Retrieval-augmented generation", explanation "See lesson L") and l2 (`multiple_choice`, options `["stdio", "HTTP+SSE", "gRPC"]`, answer "stdio"), both `new`, l1 created before l2; the clock at 2026-12-01T06:00:00Z. "Answered right" means a recall card revealed 5 s after it is shown and rated Good, or the correct option picked 5 s after it is shown; "close" means `CloseLesson`.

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
- **WHEN** card x1 is revealed and Good is sent twice without waiting
- **THEN** `queued()` holds exactly one review of x1 and the state shows card y1

#### Scenario: Answer text and duration are made safe to send
- **WHEN** `sanitizeAnswerText` is given `"  a\u0000b  "`, a 25 000-character string and `"   "`; and card x1 is revealed with nothing typed 25 hours after it was shown and rated Hard
- **THEN** it returns `"ab"`, the first 20 000 characters, and null; the queued review has `answerMode` "typed", `answerText` null and `durationMs` 86 400 000

#### Scenario: Multiple choice is graded
- **WHEN** card l2 is shown with the plan date 2026-12-01 and "stdio" is picked 4 s later; separately, on a fresh copy of the store, "gRPC" is picked
- **THEN** the shown options are a permutation of `["stdio", "HTTP+SSE", "gRPC"]` equal to `optionOrder(l2, options, 2026-12-01)` both times; the first pick queues a review with rating 3, `answerMode` "choice", `answerText` "stdio", `durationMs` 4000 and shows a graded state marked correct; the second queues rating 1 with `answerText` "gRPC" and shows a graded state marked wrong with "stdio" as the correct option

#### Scenario: Cards that cannot be multiple choice are shown as recall
- **WHEN** a `multiple_choice` card's stored options are `["only"]`, or do not contain its answer, or are not valid JSON, and a card has type `explain_back`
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
- **WHEN** `SessionProgress.of` gets a plan started at 06:00Z with review cards a and b and lesson L with card c, and the answers: (1) none; (2) a Good, b Again, c Good, lesson read; (3) as (2) plus b Hard; (4) as (3) but the lesson not read; (5) a, c Good, lesson read and b Again three times; (6) as (3) but b's Hard answer rejected; (7) as (3) but b's Hard answer at 05:59Z
- **THEN** `isComplete` is false, false, true, false, true, false, false respectively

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
- **THEN** `queued()` is empty, no error is shown, `onReviewRecorded` was not called, the state shows card y1 and x1 counts as settled

#### Scenario: A failed write keeps the card
- **WHEN** card x1 is revealed and the store's driver is closed before Good is sent
- **THEN** the state is still x1 revealed, not busy, with error `Strings.sessionSaveFailed`, and `onReviewRecorded` was not called

#### Scenario: Markdown blocks
- **WHEN** `MarkdownParser.parse` is given ``"# Title\n\nSome **bold**, *em* and `x*y`.\n\n```python\nx = 1  # **not bold**\n```\n\n- a\n  - a1\n- b\n\n1. one\n2. two\n\n> quoted\n\n---\n\n| Status | Retry? |\n|---|:---:|\n| 429 | Yes |\n| 400 |\n"``; and separately ``"```\nx\n\n# not a heading"``
- **THEN** it returns, in order: a level-1 heading "Title"; a paragraph of `Text("Some ")`, `Strong("bold")`, `Text(", ")`, `Emphasis("em")`, `Text(" and ")`, `Code("x*y")`, `Text(".")`; a code block with language "python" and text `x = 1  # **not bold**`; a bullet list with items "a" (depth 0), "a1" (depth 1), "b" (depth 0); an ordered list "one", "two" starting at 1; a quote "quoted"; a thematic break; a table with header "Status", "Retry?" and rows ["429", "Yes"] and ["400", ""]; the second input is one code block with no language and text `x\n\n# not a heading` (an unclosed fence runs to the end)

#### Scenario: Links show their target; only web links open
- **WHEN** a paragraph is `"[docs](https://example.org/a) [bad](javascript:alert(1)) [file](file:///etc/passwd) [rel](/x) <https://x.org/p> [HTTP](HTTP://Example.org)"`
- **THEN** `links()` returns six links with targets `https://example.org/a`, `javascript:alert(1)`, `file:///etc/passwd`, `/x`, `https://x.org/p` and `HTTP://Example.org`, of which exactly the first, fifth and sixth are openable

#### Scenario: Images and HTML are not interpreted
- **WHEN** the input holds `![diagram](https://evil.example/x.png)`, `<img src=x onerror=alert(1)>`, `<script>alert(1)</script>`, `\*not em\*` and `**unclosed`
- **THEN** the image is an `Image` inline with alt "diagram" and that target (not a link, not in `links()`); the two HTML snippets are `Text` with exactly their characters; the escaped text is `Text("*not em*")`; the unclosed strong is `Text("**unclosed")`

#### Scenario: Home card summary
- **WHEN** `sessionSummaryLines` is given a not-started summary with 3 reviews and lesson title "Context windows", an in-progress summary with 2 of 5 settled, and a complete summary
- **THEN** the lines contain `Strings.sessionSummaryNotStarted` with 3 and "Context windows"; `Strings.sessionSummaryInProgress` with 2 and 5; and `Strings.sessionSummaryDone`
