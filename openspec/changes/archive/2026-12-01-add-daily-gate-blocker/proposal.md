# Change: add-daily-gate-blocker

## Why

The app exists to lock social media until the day's learning is done. After #6 `add-session-screen` Edgar can do today's session and "complete" has a precise, monotonic meaning (`progressToday()`, `completedAtMs`), but nothing is locked. This change ports the working Laivavedys blocker (ADR-0001: copied, not shared) and replaces its "30 answers → 5 minutes" rule with the rules Edgar chose: a daily gate, top-ups after it, anti-gaming, a rare logged emergency unlock, and the blocked list of Laivavedys plus TikTok, X and Reddit — never phone, SMS, messaging, maps or banking.

## What changes

- **Block list and decision (`domain/blocker/BlockList.kt`, pure):** blocked packages and sites as data, Chrome and Samsung Internet address-bar view ids, overlay packages, a `NEVER_BLOCK` set checked first, `siteOf(addressBarText)` host matching, `siteOf` also strips user info and a trailing dot, and `decide(pkg, text, status)` → `Allow` / `Count(label)` / `Free(label)` (emergency: allowed, tracked, not charged) / `Block(label)` (`design.md` §7).
- **Gate rules (`domain/blocker/GateRules.kt`, pure):** `evaluate(input, now, zone)` → `GateStatus` with states `EMERGENCY`, `LOCKED_SESSION`, `LOCKED_REDO`, `LOCKED_NO_CONTENT`, `OPEN`, `OUT_OF_TIME`. The gate needs FR-18's completion **and** a *real answer* today (not under 3 s; recall with non-blank text) for every held plan card (orchestrator decision); passing it gives 20 minutes, and every 5 cards of weight after it 20 more (multiple choice ½, each card at most once a day); daily foreground usage per local date; emergency unlocks of 5 minutes, at most 3 in a rolling 7 days; day boundary in the device zone (`design.md` §2–§5).
- **Store:** `emergency_unlock` table via SQLDelight migration `1.sqm` (schema 1 → 2) with record/read functions; `SnapshotReview.hasAnswerText` (non-blank); meta keys `gate_usage`, `practice_plan` and `redo_plan`.
- **Practice and redo rounds:** `PracticePicker.pick` with `SessionController` in `SessionMode.Practice` (top-ups after the gate), and `RedoPicker.pick` with `SessionMode.Redo` (plan cards still lacking a real answer), both with the same card screen and their own meta keys (`design.md` §6).
- **`blocker/GateController.kt`:** caches the gate input, `status` `StateFlow`, `statusAt(now)` without SQL, `reportForegroundUse`, `flush`, `startEmergency`, refreshed after reviews, syncs and emergencies (`design.md` §8).
- **Android blocker (port):** `BlockerService` (AccessibilityService reading only the foreground package and the two browsers' address bars, measuring foreground time like Laivavedys), `BlockActivity` with today's progress, a button into the session, a redo round or a practice round, and the emergency button; `AndroidFocusGate`; manifest entries, `res/xml/blocker_service.xml`, two Android resource strings for the service label and description; `AppGraph` moved to its own file; `MainActivity` opens the session, redo or practice from the block screen; a stdlib CI guard `scripts/check_blocker_logging.py` against `Log.`/`println` in blocker code (`design.md` §9).
- **Shared UI:** home blocker card (onboarding instructions and settings buttons while the service is off, gate status, emergency count), "Answer n cards properly" / "Earn more time" on the session-complete view, block screen content in `ui/blocker/`; all strings in `Strings.kt`. iOS: `IosFocusGate` stub (`supported = false`), card hidden.

## Dependencies

Backlog #6 `add-session-screen` — approved and being implemented in parallel (backlog row *In progress*, not *Done*); this change must not start implementation until #6 is merged. It uses #6's `SessionController`, `SessionPlan`, `SessionProgress`, `progressToday()`, `SnapshotReview.rating/tooFast/answerMode` and the session screen. Through #6: #5 `LocalStore`, `meta`, `recordReview` (`too_fast` < 3 000 ms) and #5b `SyncEngine.status`.

## Requirement IDs

- FR-05 Daily gate — `specs/blocker/spec.md` (ADDED)
- FR-06 Top-ups — ADDED
- FR-07 Anti-gaming — ADDED
- FR-08 Emergency unlock — ADDED
- FR-09 What is blocked (never phone, SMS, messaging, maps, banking) — ADDED
- NFR-04 App UI in English — `specs/app/spec.md` (MODIFIED): the two accessibility-service resource strings join the launcher label as the only Android resource strings; new Compose strings follow it.

FR-18 is used as written (its completion definition is one of the gate's inputs; practice and redo modes add plans under other keys and do not change the daily session's behaviour). FR-01, FR-10 and FR-19 are unchanged.

## Test seams

- **Pure Kotlin** (`commonTest`, JVM via `./gradlew :learnApp:testDebugUnitTest`): `BlockList.siteOf`, `BlockList.decide`, `BlockList.NEVER_BLOCK` / `BLOCKED_APPS`; `GateRules.evaluate(GateInput, now, zone)`, `isRealAnswer`, `answerWeightHalves`, `DailyUsage.add/encode/decode`; `PracticePicker.pick(snapshot, now, zone, size)`; `RedoPicker.pick(plan, snapshot, now, zone)`.
- **Script** `scripts/check_blocker_logging.py` (stdlib), tested with `python3 -m pytest scripts/tests` and run on the repository by the `Learn app APK` job.
- **Repository:** `LocalStore` on `inMemoryDriver()` — `recordEmergencyUnlock`, `emergencyUnlocks()`, `snapshot()` (`hasAnswerText`), and `LearnDatabase.Schema.migrate(driver, 1, 2)`.
- **Controllers over the in-memory store:** `SessionController` in practice and redo modes and `GateController` with a mutable test clock and zone `Europe/Vilnius`. Observed: `GateController.status` / `statusAt(now)` values, return of `startEmergency`, stored `gate_usage`, `practice_plan`, `redo_plan` and `session_plan` meta values, `queued()` rows, `emergency_unlock` rows.
- **By hand on the CI APK** (`Learn app APK` artifact), listed in task 7's commit message: enabling the service from the onboarding card (incl. "Allow restricted settings"); Instagram, Facebook, LinkedIn, YouTube, TikTok, X, Reddit closed while locked, and instagram.com / youtube.com / x.com / reddit.com in Chrome and Samsung Internet; Phone (including an incoming call), Messages, WhatsApp, Messenger, Google Maps, a banking app, Settings and Learn to Unlock open while locked; the block screen's progress, "n cards need a real answer" and buttons; time running down only while a blocked app is in front and the screen is on; the 1-minute warning; out-of-time → practice → open again; emergency unlock for 5 minutes and its count, and the app left open closed when it ends; the CI APK installing over the previous one keeps today's session (migration); dark mode and 48 dp buttons on the new screens.

## Out of scope

- The 70 % "Easy" self-rating warning from the design doc (not in FR-07's register text; belongs with stats and streaks, later).
- Editing the blocked list in the app; blocking in browsers other than Chrome and Samsung Internet; UsageStatsManager fallback.
- Syncing the emergency log, usage or unlocks to the backend (the design doc's `sessions`/`unlocks` tables); stats and streaks.
- A minimum reading time for lessons; explain-it-back weighting (#10 decides how a passed explain-it-back answer counts).
- The iOS blocker (Screen Time API), parked per ADR-0001; `IosFocusGate` is a stub.
- Play Store distribution (sideloaded APK only).
- Laivavedys (`composeApp/`, `iosApp/`) and `backend/` are not touched.

## Changes during implementation

- Task 1: `SnapshotReview.hasAnswerText` has a default of `false`, so existing tests that build rows keep compiling; `snapshot()` always fills it.
- Task 2: `DailyUsage` is encoded with `JsonObject` (no `@Serializable` class); the constants also include `EMERGENCY_DURATION`, `EMERGENCY_WINDOW` and `MAX_USAGE_REPORT_MS`, and `GateRules.canStartEmergency(status)` is the one rule `startEmergency` and the block screen share. When more than 3 unlocks lie in the window (only possible with a moved clock), "next" is when the count drops below 3. The EMERGENCY state keeps the other fields of the underlying status (settled, total, time left).
- Task 4: `SessionController` takes `mode: SessionMode = SessionMode.Daily` before the `onReviewRecorded` lambda; `SessionMode` lives in `session/SessionMode.kt` with `PRACTICE_META_KEY` / `REDO_META_KEY`. #6 landed `progressToday()` returning the progress of the plan as read (not the stamped copy), so `GateController.refresh()` calls it for the stamp and then re-reads the plan and snapshot in one transaction to build `TodaySession`. A round counts answers at or after its start (FR-18's `>=`), so an answer in the same millisecond as opening the round counts for it; the tests move the clock between rounds.
- CI round 1: the scenarios with cards q1–q7 now say each has a synced review on 2026-11-20. Without that history a card in state `review` counts as never reviewed, so SessionBuilder (FR-01) takes lesson X as today's new lesson and puts the q cards into the daily plan, leaving nothing to practise.
- Task 5: `startEmergency(label)` stores the label only when it is a `BlockList` label, else `"Blocked app"`, so no URL or screen text can reach the log.
- Task 6: `domain/blocker/GateText.kt` holds the status lines and button labels (`gateStatusLines`, `gateAction`, `redoButtonLabel`, `halvesText`) with `GateTextTest`; `App(deps, start, startKey)` with `StartScreen`; the session screen takes a title, a complete-view action and the "nothing" text for rounds. The next emergency time shows as `yyyy-mm-dd hh:mm` (no weekday strings). The home card has no session button (the session card has it).
- Task 7: `BlockList.decideTarget(label, status)` re-decides a tracked target on each tick without reading the window again. `BlockActivity` also receives the blocked package (only a `BLOCKED_APPS` package or one of the two browsers is ever launched) so the app reopens after an emergency unlock; the manifest gains Laivavedys's `<queries>` for that and for `isActivity`. `check_blocker_logging.py` also flags `print(`, masks comments and strings, and fails when the tree has no `blocker/` folder.

- Review fixes (code and security review, no Blocking):
  - Top-ups no longer count answers on cards of today's plan (FR-06 text and the new scenario "Plan cards answered again do not count toward top-ups").
  - Picture in picture: the service also reads the packages (only) of the windows on screen (`flagRetrieveInteractiveWindows`); `BlockList.visibleBlockedApp` keeps a blocked app that is still visible tracked, charged while open and asked to close (`ACTION_DISMISS` on its window) when locked; HOME is sent only when the blocked app itself is in front. FR-09 text and scenario "A blocked app left visible in picture in picture stays tracked"; closing a PiP window is a hand check (some apps may ignore the dismiss).
  - Browser verdicts are kept per browser window id; another window of the same browser drops the old verdict.
  - An emergency unlock started by the running app also ends on the monotonic clock (`GateController(timeSource)`), FR-08 text and scenario "Setting the clock back does not stretch an emergency".
- Security re-check: the emergency deadline survives restarts and deep sleep. `GateController` takes a `BootClock` (`elapsedMs()`, `bootId`): Android `AndroidBootClock` on `SystemClock.elapsedRealtime()` and `Settings.Global.BOOT_COUNT` (a random per-process id if unreadable), iOS `ProcessBootClock` (random id per process, so an unlock ends with the app). `startEmergency` stores the end on that clock with the boot id in meta `emergency_deadline` (no schema change); a new controller reads it on its first refresh, and a different boot id ends the unlock. New scenario "Restarting after moving the clock back does not restore an emergency". The service reads each window's root once and recycles nodes and windows before API 33.
  - `SyncEngine.runsFinished` counts finished runs; the gate refreshes on it instead of the `running` flag, which a fast run could skip. `AppDependencies.create` takes `clock` and `zoneOf` (tests only) and has `AppDependenciesTest` for both refresh triggers (scenario "Recorded answers and sync runs refresh the gate"). The gate captured by the review callback is a local `lateinit`.
  - New scenario "Fifteen seconds of use are written without a flush". `GateController` and `AppDependencies.create` document the main-thread contract.
  - `check_blocker_logging.py` catches `System.out.println(`, `print(` and `printStackTrace(`, and masks char literals so `'"'` cannot hide the rest of a line.
  - Smaller: `GateRules.cardsNeedingRealAnswer(cardIds, startedAt, ...)`, public `GateRules.countedToday` (reused by `PracticePicker`), `SessionPlan.cardIds` replaces `RedoPicker.planCardIds`; the service caches the gate; `App` applies a start request once per key and never for home, and offers redo whenever `redoCount > 0` (also under an emergency); the midnight test checks settled 0; `MigrationTest` checks the migrated table's columns.

**Approved:** auto (spec-reviewer Ready), 2026-12-01
