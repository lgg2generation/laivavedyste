# Blocker

## Requirements

### Requirement: FR-05 Daily gate
Blocked apps and sites (FR-09) SHALL stay locked each local day (device time zone) until that day's session is complete (FR-18) **and** every card of today's plan that the local store still holds has at least one queued or synced *real answer* (FR-07; a rejected answer does not count) on today's local date at or after the plan's `startedAt`. The gate SHALL be decided by one pure function, `GateRules.evaluate(input, now, zone)`, from: today's session (`TodaySession`: the plan's date, `startedAt`, `completedAt`, whether it is complete, whether it is empty, settled and total cards and the plan's card ids — taken from `SessionController.progressToday()` and the stored plan), the ids of the cards and whether at least one active lesson is in the local store, the review rows, today's usage and the emergency-unlock log. The result (`GateStatus`) SHALL have one of the states, checked in this order:

- `EMERGENCY` — an emergency unlock is running (FR-08), whatever the other inputs;
- `LOCKED_SESSION` — no plan for today, or today's plan is not complete; the status carries the plan's settled and total card counts (0 and 0 without a plan);
- `LOCKED_REDO` — today's plan is complete but n of its held cards have no real answer today; the status carries n ("n cards need a real answer");
- `LOCKED_NO_CONTENT` — today's plan is complete because it is empty, and the store holds no active lesson (nothing was ever synced or approved); an empty plan on a store that holds active lessons passes the gate;
- `OPEN` — the gate is passed and unlocked time is left (FR-06);
- `OUT_OF_TIME` — the gate is passed and the unlocked time is used up (FR-06).

The gate is *passed* at `gateOpenedAt` = the later of the plan's `completedAt` and, over the plan's held cards, the time of each card's earliest real answer today (for an empty plan: its `startedAt`). Only `OPEN` and `EMERGENCY` SHALL let a blocked app or site stay in front. Passing the gate SHALL unlock 20 minutes (`DAILY_GATE_MINUTES`). A plan stored for another date counts as no plan, so at local midnight the gate SHALL lock again until the new day's gate is passed.

While the state is `LOCKED_REDO` the app SHALL offer a *redo round*: the plan's held cards without a real answer today, in plan order (`RedoPicker.pick(plan, snapshot, now, zone)`), run by `SessionController` in redo mode with the same card steps, recording and sync as FR-18 and stored under the meta key `redo_plan`; it SHALL NOT change the daily plan or its completion. A finished redo round, or one from another date, SHALL be replaced by a new pick when redo is opened again.

`GateController` SHALL hold the current `GateStatus` in a `StateFlow`, re-read its inputs from the store on `refresh()` (called at start, after every recorded review, after every sync run, after an emergency unlock and when the Android service connects), and re-evaluate the time-dependent parts (midnight, the end of an emergency, the time left) with its injected clock on every `statusAt(now)` call without reading the store.

**Scenario conventions** (all blocker scenarios): zone `Europe/Vilnius` (UTC+2 in December); "today" is 2026-12-01 local. A *typed answer* is a review row in the queued state with `answerMode` `typed`, a non-blank answer text ("x"), `tooFast` false and `durationMs` 5 000; a *choice answer* is the same with `answerMode` `choice` and the picked option as text. A *passed plan* is today's plan started at 05:30Z with one card a, complete with `completedAt` 06:00Z, and a typed answer of a at 05:59Z (so `gateOpenedAt` is 06:00Z); the store holds a and at least one active lesson. Without other words there are no usage and no emergency unlocks. Controller scenarios use the in-memory `LocalStore`, a mutable test clock and the FR-18 standard store, answering recall cards by typing "x", revealing 5 s after the card is shown and rating Good, and multiple-choice cards by picking the right option 5 s after the card is shown.

Android-only behaviour, checked by hand on the CI APK: with the accessibility service on and the gate locked, opening a blocked app or site sends the phone to the home screen and shows the block screen with today's progress (settled of total cards, or the n cards that need a real answer) and a button that opens today's session or the redo round in the app.

#### Scenario: Locked until today's session is complete
- **WHEN** `GateRules.evaluate` runs at 2026-12-01T06:30Z with (1) no plan for today, (2) today's plan with 3 of 5 cards settled and not complete, (3) the passed plan
- **THEN** the state is (1) `LOCKED_SESSION` with 0 of 0, (2) `LOCKED_SESSION` with 3 of 5, (3) `OPEN` with 1 200 000 ms left; and only (3) allows a blocked app

#### Scenario: A plan from yesterday does not open today
- **WHEN** the stored plan is dated 2026-11-30 and complete with every card answered for real on 2026-11-30, and the gate is evaluated at 2026-12-01T06:00Z
- **THEN** the state is `LOCKED_SESSION` with 0 of 0

#### Scenario: Midnight locks again
- **WHEN** the passed plan is evaluated with the same inputs at 2026-12-01T21:59:59Z and at 2026-12-01T22:00:00Z (00:00 on 2026-12-02 in Vilnius)
- **THEN** the first state is `OPEN` with 1 200 000 ms left and the second is `LOCKED_SESSION` with 0 of 0

#### Scenario: An empty store does not open the gate
- **WHEN** today's plan is empty (no cards, no lesson) and so complete, and the store holds (1) no active lesson, (2) one active lesson
- **THEN** the state is (1) `LOCKED_NO_CONTENT`, (2) `OPEN` with 1 200 000 ms left

#### Scenario: Blank or rushed answers keep the gate locked
- **WHEN** today's plan started at 05:30Z holds cards a, b, c, d, e and f, is complete with `completedAt` 06:00Z, and the answers are: a a typed answer; b a typed answer with blank text "  "; c a typed answer with `durationMs` 2 000 and `tooFast` true; d a choice answer with `durationMs` 2 000 and `tooFast` true; e a typed answer that was rejected; f a choice answer at 05:40Z; and the gate is evaluated at 06:30Z; then a typed answer of b at 06:10Z is added and it is evaluated again
- **THEN** the first state is `LOCKED_REDO` with 4 and allows no blocked app; the second is `LOCKED_REDO` with 3

#### Scenario: A card the store no longer holds needs no real answer
- **WHEN** the passed plan also holds card g, which has only a blank typed answer, and the store no longer holds g
- **THEN** the state is `OPEN` with 1 200 000 ms left

#### Scenario: Finishing the session opens the gate
- **WHEN** a `GateController` on the standard store with the clock at 2026-12-01T06:00Z is refreshed, then every card of today's session is answered right and the lesson read, and it is refreshed again
- **THEN** the first status is `LOCKED_SESSION` with 0 of 0 (no plan yet) and the second is `OPEN` with 1 200 000 ms left

#### Scenario: Recorded answers and sync runs refresh the gate
- **WHEN** the app's dependencies are built by `AppDependencies.create` on an in-memory store with sync not configured, and (1) today's session on the standard store is answered right through the app's session controller, without calling `refresh()`; (2) separately, an emergency unlock is written to the store directly and a sync run is requested
- **THEN** (1) the gate status is `OPEN` with 1 200 000 ms left; (2) it stays `LOCKED_SESSION` until the sync run ends, then is `EMERGENCY` (`SyncEngine.runsFinished` counts every finished run)

#### Scenario: A redo round opens the gate
- **WHEN** on the standard store every card of today's session is answered right except that nothing is typed on the recall cards x1, x2, y1 and l1, the lesson is read, and the controller is refreshed; then redo is opened and each card of the redo round is answered right, and the controller is refreshed again
- **THEN** after the session the status is `LOCKED_REDO` with 4; the stored `redo_plan` holds x1, x2, y1, l1 in that order and the stored `session_plan` is unchanged by the redo round; after the round the status is `OPEN` with 1 200 000 ms left

#### Scenario: A redo round is picked again when it did not help
- **WHEN** a redo round holding x1 and l1 is finished with x1 answered with nothing typed and l1 answered right, and redo is opened again
- **THEN** the new stored `redo_plan` holds only x1; and once x1 is answered right and redo is opened again, the redo state is complete with `nothingToLearn` true

### Requirement: FR-06 Top-ups
After the gate is passed, every 5 cards of counted weight (FR-07) SHALL add 20 minutes of unlocked time (`TOP_UP_CARDS`, `TOP_UP_MINUTES`). An answer SHALL count toward top-ups when its review row is queued or synced, its `reviewedAt` falls on today's local date, its `reviewedAt` is after `gateOpenedAt` (FR-05; for an empty plan, at or after its `startedAt`), and its card is not a card of today's plan (those earned the gate). Each card SHALL count at most once per local day toward top-ups, with the highest weight among its counted answers; a practice round never holds a card answered today, so this also caps the Again-requeue path at once per round. Unlocked time for the day = 20 minutes for the gate + 20 minutes per whole 5 cards of weight; time left = unlocked time − time used today, never below 0. Partial progress toward the next top-up SHALL be shown in half cards (`halvesTowardNext`, 0–9; for example 7 is "3.5 of 5 cards").

Unlocked time SHALL be used up only while a blocked app or site is in front with the screen on, as in Laivavedys: the Android service reports the milliseconds it measured with `GateController.reportForegroundUse(ms)`; each report SHALL be clamped to 0–60 000 ms; reports SHALL be charged only while the state is `OPEN` (time during an emergency unlock is never charged); usage SHALL be kept per local date (a report on a new date starts at 0) in the store's meta table under `gate_usage`, written when at least 15 s of use have accumulated since the last write and on `flush()`, and read back when a `GateController` starts.

To earn top-ups, the app SHALL offer a *practice round* once the gate is passed: up to 5 cards (`PRACTICE_ROUND_SIZE`) picked by `PracticePicker.pick(snapshot, now, zone, size)` from the cards of active lessons that are not in state `new` and have no queued or synced answer on today's local date, ordered by due time, then id. The round SHALL be run by `SessionController` in practice mode with the same card steps, recording and sync as FR-18, stored under the meta key `practice_plan`; it SHALL NOT change the daily plan or its completion. A finished round, or one from another date, SHALL be replaced by a new pick when practice is opened again; when the pick is empty the practice state SHALL be complete with `nothingToLearn` true.

Android-only behaviour, checked by hand: the unlocked time runs down only while a blocked app or site is in front and the screen is on; when it reaches 0 the app is closed and the block screen shows the cards still needed for the next top-up and a button into a practice round.

#### Scenario: Five counted cards add twenty minutes
- **WHEN** the passed plan is evaluated at 07:00Z with typed answers between 06:10Z and 06:20Z on (1) 4 distinct cards, (2) 5, (3) 11
- **THEN** the time left is (1) 1 200 000 ms with `halvesTowardNext` 8, (2) 2 400 000 ms with 0, (3) 3 600 000 ms with 2

#### Scenario: Only answers after the gate opened and today count
- **WHEN** the passed plan is evaluated at 07:00Z with typed answers on distinct cards: one at 05:59Z, one at 06:00Z exactly, five on 2026-11-30T20:00Z, five rejected ones at 06:30Z, and five dated 2026-12-02T06:00Z (a clock that was ahead)
- **THEN** none of them counts: the time left is 1 200 000 ms with `halvesTowardNext` 0

#### Scenario: Redo answers do not count toward top-ups
- **WHEN** today's plan with cards a–e completed at 06:00Z with blank typed answers, and typed answers of a–e at 06:10Z–06:14Z (the last at 06:14Z) are added, and the gate is evaluated at 07:00Z
- **THEN** the state is `OPEN` with 1 200 000 ms left and `halvesTowardNext` 0

#### Scenario: Plan cards answered again do not count toward top-ups
- **WHEN** today's plan with cards a–e started at 05:30Z is complete at 06:00Z with typed answers of a–e at 05:40Z–05:44Z, typed answers of a–e at 06:10Z–06:14Z are added, and the gate is evaluated at 07:00Z
- **THEN** the state is `OPEN` with 1 200 000 ms left and `halvesTowardNext` 0

#### Scenario: A card counts once a day
- **WHEN** after the passed plan's gate card t1 has three typed answers (ratings Again, Again, Good) at 06:10Z, 06:11Z and 06:12Z, and card t2 a choice answer at 06:13Z and a typed answer at 06:14Z
- **THEN** the time left is 1 200 000 ms with `halvesTowardNext` 4

#### Scenario: Time is used only while a blocked app is in front
- **WHEN** on a `GateController` with the gate passed (test clock 06:00Z) `reportForegroundUse` is called five times with 60 000 ms, then the clock moves one hour with no reports, then with −5 000 ms and 90 000 ms
- **THEN** the time left is 900 000 ms after the five reports, still 900 000 ms an hour later, and 840 000 ms after the last two reports (−5 000 counts as 0, 90 000 as 60 000)

#### Scenario: Out of time locks again until the next top-up
- **WHEN** the standard store also holds cards q1–q5 (state `review`, due 2026-12-05T06:00Z, lesson X, each with a synced review on 2026-11-20), today's session is answered right and the lesson read, the controller is refreshed, 60 000 ms are reported 20 times, then practice is opened and each card of the round is answered right, and the controller is refreshed
- **THEN** after the usage the state is `OUT_OF_TIME` with 0 ms left and `halvesTowardNext` 0; after the round it is `OPEN` with 1 200 000 ms left

#### Scenario: Usage survives a restart and resets at midnight
- **WHEN** with the gate passed 60 000 ms are reported 3 times, `flush()` is called, and a new `GateController` is built on the same store and refreshed; and separately `DailyUsage.add` is given usage dated 2026-12-01 with 180 000 ms, 10 000 ms and the time 2026-12-01T22:00:30Z
- **THEN** the new controller shows 1 020 000 ms left and the stored `gate_usage` is dated 2026-12-01 with 180 000 ms; `DailyUsage.add` returns usage dated 2026-12-02 with 10 000 ms

#### Scenario: Fifteen seconds of use are written without a flush
- **WHEN** with the gate passed 15 000 ms are reported once and a new `GateController` is built on the same store and refreshed, without `flush()`
- **THEN** it shows 1 185 000 ms left

#### Scenario: Flush writes short use
- **WHEN** with the gate passed 10 000 ms are reported once, then (1) a new `GateController` is built on the same store and refreshed, (2) `flush()` is called and another new `GateController` is built and refreshed
- **THEN** (1) shows 1 200 000 ms left (less than 15 s, not written yet) and (2) shows 1 190 000 ms left

#### Scenario: Only open time is charged
- **WHEN** 60 000 ms are reported while the state is (1) `EMERGENCY`, (2) `LOCKED_SESSION`, (3) `OUT_OF_TIME`
- **THEN** the time used today is unchanged in each case

#### Scenario: A practice round picks learned cards not yet answered today
- **WHEN** `PracticePicker.pick` runs at 2026-12-01T09:00Z with size 5 on cards: p1–p6 in state `review` of active lessons with due times 2026-12-03T12:00Z, 12-02T12:00Z, 12-05T06:00Z, 12-04T12:00Z, 12-06T12:00Z, 12-02T12:00Z (p6's id sorts after p2's), p7 in state `review` with a queued answer at 2026-12-01T07:00Z, p8 in state `new`, p9 in state `review` of an archived lesson, p10 in state `review`, due 2026-12-05T12:00Z, with only a rejected answer today
- **THEN** it returns p2, p6, p1, p4, p3 in that order; with size 10 it returns p2, p6, p1, p4, p3, p10, p5; and on a store holding only p7, p8 and p9 it returns an empty list

#### Scenario: Practice answers count and leave the daily plan alone
- **WHEN** the standard store also holds cards q1–q5 (state `review`, due 2026-12-05T06:00Z, lesson X, each with a synced review on 2026-11-20), today's session is answered right and the lesson read by 06:01Z, practice is opened at 06:05Z and each card of the round is answered right
- **THEN** the stored `practice_plan` holds q1, q2, q3, q4, q5 and the stored `session_plan` is unchanged by the round; `queued()` holds five more reviews; after `refresh()` the gate shows 2 400 000 ms left

#### Scenario: Reopening practice gives a fresh pick
- **WHEN** the standard store also holds cards q1–q7 (state `review`, due 2026-12-05T06:00Z, lesson X, each with a synced review on 2026-11-20), the gate is passed, a practice round is opened and answered right, practice is opened again and answered right, and practice is opened a third time
- **THEN** the first stored `practice_plan` holds q1–q5, the second q6 and q7, and the third opening is complete with `nothingToLearn` true

### Requirement: FR-07 Anti-gaming
Only real recall SHALL count, toward the gate (FR-05) and toward top-ups (FR-06). An answer is a *real answer* when it is not `tooFast` (shorter than 3 000 ms, set by `LocalStore.recordReview` and by the backend) and either its `answerMode` is `choice` or it has a non-blank answer text (`SnapshotReview.hasAnswerText` = the text is not null and not blank; a typed or spoken answer). Toward top-ups an answer SHALL weigh, in half cards: 0 when it is not a real answer, 1 (one half) for a `choice` answer, 2 (one whole card) otherwise. Weights of different cards SHALL be added before dividing into whole top-ups, so 10 multiple-choice cards make one top-up.

#### Scenario: Answers under three seconds do not count
- **WHEN** after the passed plan's gate there are typed answers on cards t1–t5 with `durationMs` 2 999 (`tooFast` true), then on t6–t10 with `durationMs` 3 000 (`tooFast` false)
- **THEN** after the first five the time left is 1 200 000 ms with `halvesTowardNext` 0; after all ten it is 2 400 000 ms with 0

#### Scenario: Multiple choice counts half
- **WHEN** after the passed plan's gate there are choice answers on (1) 5 distinct cards, (2) 10, (3) 9 plus a typed answer on a tenth card
- **THEN** the time left is (1) 1 200 000 ms with `halvesTowardNext` 5, (2) 2 400 000 ms with 0, (3) 2 400 000 ms with 1

#### Scenario: A blank recall answer does not count
- **WHEN** after the passed plan's gate there are typed answers on t1–t5 with no answer text, on t6–t10 with the text "   ", and on t11–t15 with the text "x"
- **THEN** the time left is 2 400 000 ms with `halvesTowardNext` 0 (only t11–t15 count); and `snapshot()` reports `hasAnswerText` false for t1 and t6 and true for t11

### Requirement: FR-08 Emergency unlock
While the gate does not allow blocked apps (`LOCKED_SESSION`, `LOCKED_REDO`, `LOCKED_NO_CONTENT` or `OUT_OF_TIME`), Edgar SHALL be able to start an emergency unlock that lets every blocked app and site stay in front for 5 minutes of wall-clock time from the tap (`EMERGENCY_MINUTES`); an unlock is *running* when `startedAt ≤ now < endsAt`; an unlock also ends when 5 minutes have passed on the boot clock (`BootClock`: Android `SystemClock.elapsedRealtime()`, which counts deep sleep), whose end is stored with the boot id (Android `Settings.Global.BOOT_COUNT`) in the meta key `emergency_deadline`; after a reboot (another boot id) the stored unlock has ended. So neither setting the wall clock back nor restarting the app or the phone can stretch it. At most 3 emergency unlocks (`EMERGENCY_PER_WEEK`) SHALL be started in any rolling 7 × 24 hours: an unlock counts while its start lies after `now − 7 days`, including starts later than `now` (a clock moved back). Each unlock SHALL be logged in the local store's `emergency_unlock` table (SQLDelight, added by migration `1.sqm`, schema version 2) with its id, start, end and the label of the app or site it was started from (for example "Instagram"; never a URL or screen text). `GateController.startEmergency(label)` SHALL return false and log nothing when the gate allows blocked apps, when an emergency unlock is running, or when 3 unlocks lie in the window; the status SHALL show the unlocks left and, when none is left, when the next one becomes available (the oldest start in the window + 7 days).

Android-only behaviour, checked by hand: the block screen offers "Emergency unlock (5 min)" with the number left, or the time the next one becomes available; tapping it closes the block screen and the blocked app opens; after 5 minutes it is closed again while still in front.

#### Scenario: An emergency unlock opens for five minutes and is logged
- **WHEN** the gate is `LOCKED_SESSION` at 2026-12-01T06:00Z and `startEmergency("Instagram")` is called, and the status is read at 06:04:59Z and 06:05:00Z
- **THEN** it returns true; the store's `emergency_unlock` table holds one row with start 06:00:00Z, end 06:05:00Z and label "Instagram"; the state is `EMERGENCY` with 2 left at 06:04:59Z, and `LOCKED_SESSION` at 06:05:00Z

#### Scenario: Setting the clock back does not stretch an emergency
- **WHEN** the gate is `LOCKED_SESSION` at 06:00Z, `startEmergency("Instagram")` returns true, 5 minutes pass on the controller's boot clock and the wall clock shows 06:01Z
- **THEN** `statusAt(06:01Z)` is `LOCKED_SESSION`

#### Scenario: Restarting after moving the clock back does not restore an emergency
- **WHEN** an emergency unlock is started at 06:00Z, the wall clock is set to show 06:01Z, and a new `GateController` is built on the same store and refreshed (1) on the same boot 1 minute later on the boot clock, (2) on the same boot 5 minutes later, (3) after a reboot (another boot id, boot clock near 0)
- **THEN** the state is (1) `EMERGENCY`, (2) `LOCKED_SESSION`, (3) `LOCKED_SESSION`

#### Scenario: Three in seven days
- **WHEN** the gate is `LOCKED_SESSION` throughout, emergency unlocks are logged at 2026-11-30T06:00Z, 2026-12-01T06:00Z and 2026-12-02T06:00Z, and `startEmergency` is called at 2026-12-03T06:00Z and at 2026-12-07T06:00:00Z
- **THEN** the first call returns false, logs nothing, and the status shows 0 left and the next one available at 2026-12-07T06:00Z; the second call returns true

#### Scenario: Not while the gate is open or another emergency runs
- **WHEN** `startEmergency` is called (1) while the state is `OPEN`, (2) at 06:02Z while an emergency started at 06:00Z is running
- **THEN** both calls return false and the log is unchanged

#### Scenario: A clock moved back does not give unlocks back
- **WHEN** the gate is `LOCKED_SESSION`, three emergency unlocks are logged at 2026-12-10T06:00Z, 12-10T07:00Z and 12-10T08:00Z and `startEmergency` is called at 2026-12-01T06:00Z
- **THEN** it returns false and logs nothing

#### Scenario: The log survives the schema upgrade
- **WHEN** an in-memory database is created at schema version 1 (the version 1 tables, without `emergency_unlock`), holds a review row and `LearnDatabase.Schema.migrate(driver, 1, 2)` runs
- **THEN** `LearnDatabase.Schema.version` is 2, the review row is still there, and an emergency unlock recorded afterwards is read back with the same start, end and label

### Requirement: FR-09 What is blocked
The blocker SHALL block exactly these apps — Instagram (`com.instagram.android`, `com.instagram.lite`), Facebook (`com.facebook.katana`, `com.facebook.lite`), LinkedIn (`com.linkedin.android`), YouTube (`com.google.android.youtube`), TikTok (`com.zhiliaoapp.musically`, `com.ss.android.ugc.trill`, `com.zhiliaoapp.musically.go`), X (`com.twitter.android`) and Reddit (`com.reddit.frontpage`) — and these sites when they are the host, or a subdomain of the host, shown in the address bar of Chrome (`com.android.chrome`) or Samsung Internet (`com.sec.android.app.sbrowser`): `instagram.com`, `facebook.com`, `fb.com`, `linkedin.com`, `youtube.com`, `youtu.be`, `tiktok.com`, `x.com`, `twitter.com`, `reddit.com`, `redd.it`. The host SHALL be taken from the address-bar text by `BlockList.siteOf(text)`: trimmed and lowercased, without scheme, without user info (anything up to the last `@` before the first `/`), cut at the first `/`, `?`, `#` or `:`, and without a trailing dot. The lists SHALL be data in one file (`domain/blocker/BlockList.kt`), and the decision for a window SHALL be one pure function `BlockList.decide(packageName, addressBarText, status)` returning `Allow` (not a target), `Count(label)` (allowed and charged: state `OPEN`), `Free(label)` (allowed, not charged, still tracked: state `EMERGENCY`) or `Block(label)`. The service SHALL keep tracking a `Free` target and re-decide on every tick, so it is closed when the emergency ends.

Any package not in the blocked-app list SHALL be allowed, and these SHALL never be blocked whatever the lists say: phone, dialer and in-call apps, SMS and messaging apps (including Messenger `com.facebook.orca`, WhatsApp, Telegram, Signal, Viber), maps and navigation apps, banking apps, system UI and settings, Learn to Unlock itself (`lt.ekdev.learnunlock`, so its own YouTube player (#8) is never blocked) and Laivavedys (`lt.laivavedys.testai`). A `NEVER_BLOCK` set naming the known phone, in-call, SMS, messaging, maps, settings and own packages SHALL be checked first in `decide`, and a test SHALL fail when it shares a package with the blocked-app list. The address bar SHALL be read only for the two browsers named above.

The Android `BlockerService` (an AccessibilityService copied from Laivavedys, ADR-0001) SHALL read only: the package name and window class name of accessibility window events, the default keyboard's package (`Settings.Secure.DEFAULT_INPUT_METHOD`), the package of the active window and of the other windows on screen (`flagRetrieveInteractiveWindows`, package only), and the text of the two browsers' address-bar views. A blocked app still visible while another app is in front (picture in picture, split screen; `BlockList.visibleBlockedApp(packages)`) SHALL stay tracked: its time is charged while open, and when the gate no longer allows it the service asks its window to close; the service sends the phone to the home screen only when the blocked app itself is in front. It MUST NOT store, log or send screen content or URLs; the `Learn app APK` CI job SHALL fail when a Kotlin file under a `blocker/` folder of `learnApp/src/` calls `Log.`, `println`, `print` or `printStackTrace` outside comments and strings (`scripts/check_blocker_logging.py`, stdlib). Android-only behaviour, checked by hand on the CI APK: each blocked app and site is closed while the gate is locked; Phone (including an incoming call), Messages, WhatsApp, Messenger, Google Maps, a banking app, Settings and Learn to Unlock open normally while it is locked; the onboarding card on the home screen explains how to switch the service on (including "Allow restricted settings" for a sideloaded APK) and opens the system screens for it.

#### Scenario: Blocked apps
- **WHEN** `decide` is called with a `LOCKED_SESSION` status and each blocked package, and with an `OPEN` status and `com.instagram.android`
- **THEN** each blocked package gives `Block` with its label (Instagram, Facebook, LinkedIn, YouTube, TikTok, X, Reddit); `OPEN` gives `Count("Instagram")`

#### Scenario: An emergency is tracked and ends
- **WHEN** an emergency unlock runs from 06:00Z to 06:05Z with the gate otherwise `LOCKED_SESSION`, and `decide` is called for `com.instagram.android` with `GateRules.evaluate`'s status at 06:04:59Z and at 06:05:00Z
- **THEN** the first gives `Free("Instagram")` and the second `Block("Instagram")`

#### Scenario: Blocked sites in Chrome and Samsung Internet
- **WHEN** `decide` is called with a locked status for `com.android.chrome` with the address bar texts `instagram.com/p/1`, `https://m.facebook.com/`, `WWW.YOUTUBE.COM`, `youtu.be/abc`, `x.com`, `old.reddit.com/r/kotlin`, `www.tiktok.com/@a`, `https://user@instagram.com/`, `instagram.com.`, and for `com.sec.android.app.sbrowser` with `https://twitter.com/home`
- **THEN** each gives `Block` with the site's label (Instagram, Facebook, YouTube, YouTube, X, Reddit, TikTok, Instagram, Instagram, X)

#### Scenario: Look-alike hosts and searches are not blocked
- **WHEN** `decide` is called with a locked status for `com.android.chrome` with `box.com`, `notinstagram.com`, `instagram.com.example.org/x`, `https://instagram.com@example.org/`, `google.com/search?q=instagram.com`, `instagram`, an empty text and no text
- **THEN** each gives `Allow`

#### Scenario: Other browsers' address bars are not read
- **WHEN** `decide` is called with a locked status for `org.mozilla.firefox` and `lt.ekdev.learnunlock` with the address bar text `instagram.com`
- **THEN** both give `Allow`

#### Scenario: Never-block apps stay open
- **WHEN** `decide` is called with a locked status for every package in `NEVER_BLOCK` (at least `com.google.android.dialer`, `com.samsung.android.dialer`, `com.android.incallui`, `com.samsung.android.incallui`, `com.android.phone`, `com.google.android.apps.messaging`, `com.samsung.android.messaging`, `com.whatsapp`, `com.facebook.orca`, `org.telegram.messenger`, `org.thoughtcrime.securesms`, `com.viber.voip`, `com.google.android.apps.maps`, `com.waze`, `com.android.settings`, `com.android.systemui`, `lt.ekdev.learnunlock`, `lt.laivavedys.testai`) and for an unknown package `lt.example.bank`
- **THEN** each gives `Allow`, and `NEVER_BLOCK` and the blocked-app list have no package in common

#### Scenario: A blocked app left visible in picture in picture stays tracked
- **WHEN** `BlockList.visibleBlockedApp` gets the visible packages `com.google.android.apps.maps`, `com.google.android.youtube`, `com.android.systemui`; then only Maps and system UI; then only Chrome and WhatsApp
- **THEN** it returns `com.google.android.youtube` (whose `decideTarget` is `Block("YouTube")` while locked and `Count("YouTube")` while open), then null, then null

#### Scenario: No logging in blocker code
- **WHEN** `scripts/check_blocker_logging.py` runs on fixture trees whose `blocker/` folder holds a file calling `Log.d(`, `println(`, `System.out.println(`, `print(`, `printStackTrace(`, or `Log.w(` after a `'"'` char literal (and on the repository in the CI job)
- **THEN** it exits 1 with an `::error` annotation naming the file for both fixtures, exits 0 on a clean fixture, and the CI job passes on the repository
