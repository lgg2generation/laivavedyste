# Change: add-daily-gate-blocker

## Why

The app exists to lock social media until the day's learning is done. After #6 `add-session-screen` Edgar can do today's session and "complete" has a precise, monotonic meaning (`progressToday()`, `completedAtMs`), but nothing is locked. This change ports the working Laivavedys blocker (ADR-0001: copied, not shared) and replaces its "30 answers → 5 minutes" rule with the rules Edgar chose: a daily gate, top-ups after it, anti-gaming, a rare logged emergency unlock, and the blocked list of Laivavedys plus TikTok, X and Reddit — never phone, SMS, messaging, maps or banking.

## What changes

- **Block list and decision (`domain/blocker/BlockList.kt`, pure):** blocked packages and sites as data, Chrome and Samsung Internet address-bar view ids, overlay packages, a `NEVER_BLOCK` set checked first, `siteOf(addressBarText)` host matching, and `decide(pkg, text, status)` → `Allow` / `Count(label)` / `Block(label)` (`design.md` §7).
- **Gate rules (`domain/blocker/GateRules.kt`, pure):** `evaluate(input, now, zone)` → `GateStatus` with states `LOCKED_SESSION`, `LOCKED_NO_CONTENT`, `OPEN`, `OUT_OF_TIME`, `EMERGENCY`; the session gives 20 minutes, every 5 counted cards after completion 20 more; answer weights in halves (too fast 0, multiple choice ½, recall 1 only with typed text); daily foreground usage per local date; emergency unlocks of 5 minutes, at most 3 in a rolling 7 days; day boundary in the device zone (`design.md` §2–§5).
- **Store:** `emergency_unlock` table via SQLDelight migration `1.sqm` (schema 1 → 2) with record/read functions; `SnapshotReview.hasAnswerText`; meta keys `gate_usage` and `practice_plan`.
- **Practice rounds:** `PracticePicker.pick` and `SessionController` in `SessionMode.Practice`, so top-ups can be earned once the daily plan is complete, with the same card screen (`design.md` §6).
- **`blocker/GateController.kt`:** caches the gate input, `status` `StateFlow`, `statusAt(now)` without SQL, `reportForegroundUse`, `flush`, `startEmergency`, refreshed after reviews, syncs and emergencies (`design.md` §8).
- **Android blocker (port):** `BlockerService` (AccessibilityService reading only the foreground package and the two browsers' address bars, measuring foreground time like Laivavedys), `BlockActivity` with today's progress, a button into the session or a practice round, and the emergency button; `AndroidFocusGate`; manifest entries, `res/xml/blocker_service.xml`, two Android resource strings for the service label and description; `AppGraph` moved to its own file; `MainActivity` opens the session or practice from the block screen (`design.md` §9).
- **Shared UI:** home blocker card (onboarding instructions and settings buttons while the service is off, gate status, emergency count), "Earn more time" on the session-complete view, block screen content in `ui/blocker/`; all strings in `Strings.kt`. iOS: `IosFocusGate` stub (`supported = false`), card hidden.

## Dependencies

Backlog #6 `add-session-screen` — approved and being implemented in parallel (backlog row *In progress*, not *Done*); this change must not start implementation until #6 is merged. It uses #6's `SessionController`, `SessionPlan`, `SessionProgress`, `progressToday()`, `SnapshotReview.rating/tooFast/answerMode` and the session screen. Through #6: #5 `LocalStore`, `meta`, `recordReview` (`too_fast` < 3 000 ms) and #5b `SyncEngine.status`.

## Requirement IDs

- FR-05 Daily gate — `specs/blocker/spec.md` (ADDED)
- FR-06 Top-ups — ADDED
- FR-07 Anti-gaming — ADDED
- FR-08 Emergency unlock — ADDED
- FR-09 What is blocked (never phone, SMS, messaging, maps, banking) — ADDED
- NFR-04 App UI in English — unchanged; new strings follow it.

FR-18 is used as written (its completion definition is the gate's input; practice mode adds a second plan under another key and does not change the daily session's behaviour). FR-01, FR-10 and FR-19 are unchanged.

## Test seams

- **Pure Kotlin** (`commonTest`, JVM via `./gradlew :learnApp:testDebugUnitTest`): `BlockList.siteOf`, `BlockList.decide`, `BlockList.NEVER_BLOCK` / `BLOCKED_APPS`; `GateRules.evaluate(GateInput, now, zone)`, `answerWeightHalves`, `DailyUsage.add/encode/decode`; `PracticePicker.pick(snapshot, now, zone, size)`.
- **Repository:** `LocalStore` on `inMemoryDriver()` — `recordEmergencyUnlock`, `emergencyUnlocks()`, `snapshot()` (`hasAnswerText`), and `LearnDatabase.Schema.migrate(driver, 1, 2)`.
- **Controllers over the in-memory store:** `SessionController` in practice mode and `GateController` with a mutable test clock and zone `Europe/Vilnius`. Observed: `GateController.status` / `statusAt(now)` values, return of `startEmergency`, stored `gate_usage`, `practice_plan` and `session_plan` meta values, `queued()` rows, `emergency_unlock` rows.
- **By hand on the CI APK** (`Learn app APK` artifact), listed in task 7's commit message: enabling the service from the onboarding card (incl. "Allow restricted settings"); Instagram, Facebook, LinkedIn, YouTube, TikTok, X, Reddit closed while locked, and instagram.com / youtube.com / x.com / reddit.com in Chrome and Samsung Internet; Phone, Messages, WhatsApp, Messenger, Google Maps, a banking app, Settings and Learn to Unlock open while locked; the block screen's progress and buttons; time running down only while a blocked app is in front and the screen is on; the 1-minute warning; out-of-time → practice → open again; emergency unlock for 5 minutes and its count; the CI APK installing over the previous one keeps today's session (migration); dark mode and 48 dp buttons on the new screens.

## Out of scope

- The 70 % "Easy" self-rating warning from the design doc (not in FR-07's register text; belongs with stats and streaks, later).
- Editing the blocked list in the app; blocking in browsers other than Chrome and Samsung Internet; UsageStatsManager fallback.
- Syncing the emergency log, usage or unlocks to the backend (the design doc's `sessions`/`unlocks` tables); stats and streaks.
- A minimum reading time for lessons; explain-it-back weighting (#10 decides how a passed explain-it-back answer counts).
- The iOS blocker (Screen Time API), parked per ADR-0001; `IosFocusGate` is a stub.
- Play Store distribution (sideloaded APK only).
- Laivavedys (`composeApp/`, `iosApp/`) and `backend/` are not touched.

## Changes during implementation

None yet.
