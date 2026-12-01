## ADDED Requirements

### Requirement: FR-05 Daily gate
Blocked apps and sites (FR-09) SHALL stay locked each local day (device time zone) until that day's session is complete (FR-18). The gate SHALL be decided by one pure function, `GateRules.evaluate(input, now, zone)`, from: today's session (`TodaySession`: the plan's date, `startedAt`, `completedAt`, whether it is complete, whether it is empty, settled and total cards — taken from `SessionController.progressToday()` and the stored plan), whether the local store holds at least one active lesson, today's review rows, today's usage and the emergency-unlock log. The result (`GateStatus`) SHALL have one of the states:

- `LOCKED_SESSION` — no plan for today, or today's plan is not complete; the status carries the plan's settled and total card counts (0 and 0 without a plan);
- `LOCKED_NO_CONTENT` — today's plan is complete because it is empty, and the store holds no active lesson (nothing was ever synced or approved); an empty plan on a store that holds active lessons opens the gate;
- `OPEN` — the session is complete and unlocked time is left (FR-06);
- `OUT_OF_TIME` — the session is complete and the unlocked time is used up (FR-06);
- `EMERGENCY` — an emergency unlock is running (FR-08), whatever the other inputs.

Only `OPEN` and `EMERGENCY` SHALL let a blocked app or site stay in front. Completing the session SHALL unlock 20 minutes (`DAILY_GATE_MINUTES`). A plan stored for another date counts as no plan, so at local midnight the gate SHALL lock again until the new day's session is complete. `GateController` SHALL hold the current `GateStatus` in a `StateFlow`, re-read its inputs from the store on `refresh()` (called at start, after every recorded review, after every sync run, after an emergency unlock and when the Android service connects), and re-evaluate the time-dependent parts (midnight, the end of an emergency, the time left) with its injected clock on every `statusAt(now)` call without reading the store.

Android-only behaviour, checked by hand on the CI APK: with the accessibility service on and the gate locked, opening a blocked app or site sends the phone to the home screen and shows the block screen with today's progress (settled of total cards) and a button that opens today's session in the app.

#### Scenario: Locked until today's session is complete
- **WHEN** `GateRules.evaluate` runs at 2026-12-01T06:00Z (zone `Europe/Vilnius`) on a store with active lessons, no emergency unlocks and no usage, with (1) no plan for today, (2) today's plan with 3 of 5 cards settled and not complete, (3) today's plan complete with `completedAt` 05:50Z
- **THEN** the state is (1) `LOCKED_SESSION` with 0 of 0, (2) `LOCKED_SESSION` with 3 of 5, (3) `OPEN` with 1 200 000 ms left; and only (3) allows a blocked app

#### Scenario: A plan from yesterday does not open today
- **WHEN** the stored plan is dated 2026-11-30 and complete, and the gate is evaluated at 2026-12-01T06:00Z
- **THEN** the state is `LOCKED_SESSION` with 0 of 0

#### Scenario: Midnight locks again
- **WHEN** today's (2026-12-01) plan completed at 2026-12-01T07:00Z with no usage, and the gate is evaluated with the same inputs at 2026-12-01T21:59:59Z and at 2026-12-01T22:00:00Z (00:00 on 2026-12-02 in Vilnius)
- **THEN** the first state is `OPEN` with 1 200 000 ms left and the second is `LOCKED_SESSION` with 0 of 0

#### Scenario: An empty store does not open the gate
- **WHEN** today's plan is empty (no cards, no lesson) and so complete, and the store holds (1) no active lesson, (2) one active lesson
- **THEN** the state is (1) `LOCKED_NO_CONTENT`, (2) `OPEN` with 1 200 000 ms left

#### Scenario: Finishing the session opens the gate
- **WHEN** a `GateController` runs on the in-memory store with the FR-18 standard store, test clock at 2026-12-01T06:00Z and zone `Europe/Vilnius`, it is refreshed, then every card of today's session is answered right through `SessionController` and the lesson read, and it is refreshed again
- **THEN** the first status is `LOCKED_SESSION` with 0 of 0 (no plan yet) and the second is `OPEN` with 1 200 000 ms left

### Requirement: FR-06 Top-ups
After the daily gate, every 5 counted cards (FR-07) SHALL add 20 minutes of unlocked time (`TOP_UP_CARDS`, `TOP_UP_MINUTES`). Answers SHALL count toward top-ups when their review row is queued or synced, their `reviewedAt` falls on today's local date, and their `reviewedAt` is after today's plan's `completedAt` (for an empty plan, at or after its `startedAt`). Unlocked time for the day = 20 minutes for the gate + 20 minutes per whole 5 counted cards; time left = unlocked time − time used today, never below 0. Partial progress toward the next top-up SHALL be shown (for example "3.5 of 5 cards").

Unlocked time SHALL be used up only while a blocked app or site is in front with the screen on, as in Laivavedys: the Android service reports the milliseconds it measured with `GateController.reportForegroundUse(ms)`; each report SHALL be clamped to 0–60 000 ms; usage SHALL be kept per local date (a report on a new date starts at 0) in the store's meta table under `gate_usage`, written at least every 15 s of reported use and on `flush()`, and read back when a `GateController` starts. Reports SHALL be charged only while the state is `OPEN`; time used during an emergency unlock SHALL NOT be charged.

To earn top-ups, the app SHALL offer a *practice round* once today's session is complete: up to 5 cards (`PRACTICE_ROUND_SIZE`) picked by `PracticePicker.pick(snapshot, now, zone, size)` from the cards of active lessons that are not in state `new` and have no counted answer on today's local date, ordered by due time, then id. The round SHALL be run by `SessionController` in practice mode with the same card steps, recording and sync as FR-18, stored under the meta key `practice_plan`; it SHALL NOT change the daily plan or its completion. A finished round, or one from another date, SHALL be replaced by a new pick when practice is opened again; when the pick is empty the app SHALL say there is nothing left to practise today.

Android-only behaviour, checked by hand: the unlocked time runs down only while a blocked app or site is in front and the screen is on; when it reaches 0 the app is closed and the block screen shows the cards still needed for the next top-up and a button into a practice round.

#### Scenario: Five counted cards add twenty minutes
- **WHEN** today's plan completed at 06:00Z and the gate is evaluated at 07:00Z with (1) 4 counted typed answers between 06:10Z and 06:20Z, (2) 5, (3) 11, and no usage
- **THEN** the time left is (1) 1 200 000 ms with 4 of 5 toward the next top-up, (2) 2 400 000 ms with 0 of 5, (3) 3 600 000 ms with 1 of 5

#### Scenario: Only answers after completion and today count
- **WHEN** today's plan completed at 06:00Z and there are counted typed answers at 05:59Z, at 06:00Z exactly, five on 2026-11-30T20:00Z, and five rejected ones at 06:30Z
- **THEN** none of them counts: the time left is 1 200 000 ms with 0 of 5

#### Scenario: Time is used only while a blocked app is in front
- **WHEN** on a `GateController` with today's session complete (test clock 06:00Z) `reportForegroundUse` is called five times with 60 000 ms, then the clock moves one hour with no reports, then with −5 000 ms and 90 000 ms
- **THEN** the time left is 900 000 ms after the five reports, still 900 000 ms an hour later, and 840 000 ms after the last two reports (−5 000 counts as 0, 90 000 as 60 000)

#### Scenario: Out of time locks again until the next top-up
- **WHEN** today's session is complete and 60 000 ms are reported 20 times, then 5 counted typed answers are recorded through a practice round and the controller is refreshed
- **THEN** the state is `OUT_OF_TIME` with 0 ms left and 0 of 5 after the usage, and `OPEN` with 1 200 000 ms left after the answers

#### Scenario: Usage survives a restart and resets at midnight
- **WHEN** with today's session complete 60 000 ms are reported 3 times, `flush()` is called, and a new `GateController` is built on the same store and refreshed; and separately `DailyUsage.add` is given usage dated 2026-12-01 with 180 000 ms, 10 000 ms and the time 2026-12-01T22:00:30Z (zone `Europe/Vilnius`)
- **THEN** the new controller shows 1 020 000 ms left and the stored `gate_usage` is dated 2026-12-01 with 180 000 ms; `DailyUsage.add` returns usage dated 2026-12-02 with 10 000 ms

#### Scenario: Emergency time is not charged
- **WHEN** an emergency unlock is running and 60 000 ms are reported
- **THEN** after the emergency ends the time used today is unchanged; and 60 000 ms reported while the state is `LOCKED_SESSION` or `OUT_OF_TIME` do not change it either

#### Scenario: A practice round picks learned cards not yet answered today
- **WHEN** `PracticePicker.pick` runs at 2026-12-01T09:00Z with size 5 on cards: p1–p6 in state `review` of active lessons with due times 2026-12-03, 12-02, 12-05, 12-04, 12-06, 12-02 (p6's id sorts after p2's), p7 in state `review` answered at 2026-12-01T07:00Z, p8 in state `new`, p9 in state `review` of an archived lesson, p10 in state `review` with only a rejected answer today
- **THEN** it returns p2, p6, p1, p4, p3 in that order; with size 10 it returns p2, p6, p1, p4, p3, p10, p5; and on a store holding only p7, p8 and p9 it returns an empty list

#### Scenario: Practice answers count and leave the daily plan alone
- **WHEN** today's session of the FR-18 standard store is complete at 06:01Z, practice is opened at 06:05Z on a store that also holds learned cards q1–q5, and each card of the round is revealed 5 s after it is shown with the text "x" typed and rated Good
- **THEN** the stored `practice_plan` holds q1–q5 (in `PracticePicker` order) and the stored `session_plan` is unchanged; `queued()` holds five new reviews; after `refresh()` the gate shows 2 400 000 ms left

#### Scenario: Nothing left to practise
- **WHEN** practice is opened and `PracticePicker.pick` returns no card
- **THEN** the practice state is complete with `nothingToLearn` true and no `practice_plan` with cards is stored

### Requirement: FR-07 Anti-gaming
An answer SHALL count toward top-ups (FR-06) by its weight, kept in half cards: an answer with `tooFast` (shorter than 3 000 ms, set by `LocalStore.recordReview` and by the backend) SHALL weigh 0; a multiple-choice answer (`answerMode` `choice`) SHALL weigh one half; any other answer SHALL weigh one whole card only when it has a non-blank answer text (a typed or spoken answer), and 0 without one. Weights SHALL be added before dividing into whole top-ups, so 10 multiple-choice answers make one top-up.

#### Scenario: Answers under three seconds do not count
- **WHEN** today's plan completed at 06:00Z and after it there are 5 typed answers with `durationMs` 2 999 (`tooFast` true), then 5 with `durationMs` 3 000 (`tooFast` false)
- **THEN** after the first five the time left is 1 200 000 ms with 0 of 5; after all ten it is 2 400 000 ms with 0 of 5

#### Scenario: Multiple choice counts half
- **WHEN** after completion there are (1) 5 counted `choice` answers, (2) 10, (3) 9 plus 1 typed answer
- **THEN** the time left is (1) 1 200 000 ms with 2.5 of 5, (2) 2 400 000 ms with 0 of 5, (3) 2 400 000 ms with 0.5 of 5 (9 halves + 2 halves = 11 halves: one top-up and one half toward the next)

#### Scenario: A blank recall answer does not count
- **WHEN** after completion there are 5 `typed` answers of 5 s with no answer text and 5 with answer text "x"
- **THEN** the time left is 2 400 000 ms with 0 of 5 (only the second five count)

### Requirement: FR-08 Emergency unlock
While the gate does not allow blocked apps (`LOCKED_SESSION`, `LOCKED_NO_CONTENT` or `OUT_OF_TIME`), Edgar SHALL be able to start an emergency unlock that lets every blocked app and site stay in front for 5 minutes of wall-clock time from the tap (`EMERGENCY_MINUTES`). At most 3 emergency unlocks (`EMERGENCY_PER_WEEK`) SHALL be started in any rolling 7 × 24 hours: an unlock counts while its start lies after `now − 7 days`, including starts later than `now` (a clock moved back). Each unlock SHALL be logged in the local store's `emergency_unlock` table (SQLDelight, added by migration `1.sqm`, schema version 2) with its id, start, end and the label of the app or site it was started from (for example "Instagram"; never a URL or screen text). `GateController.startEmergency(label)` SHALL return false and log nothing when the gate allows blocked apps, when an emergency unlock is running, or when 3 unlocks lie in the window; the status SHALL show the unlocks left and, when none is left, when the next one becomes available (the oldest start in the window + 7 days).

Android-only behaviour, checked by hand: the block screen offers "Emergency unlock (5 min)" with the number left, or the time the next one becomes available; tapping it closes the block screen and the blocked app opens; after 5 minutes it is closed again.

#### Scenario: An emergency unlock opens for five minutes and is logged
- **WHEN** the gate is `LOCKED_SESSION` at 2026-12-01T06:00Z and `startEmergency("Instagram")` is called, and the status is read at 06:04:59Z and 06:05:00Z
- **THEN** it returns true; the store's `emergency_unlock` table holds one row with start 06:00:00Z, end 06:05:00Z and label "Instagram"; the state is `EMERGENCY` until 06:05:00Z with 2 left at 06:04:59Z, and `LOCKED_SESSION` at 06:05:00Z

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
The blocker SHALL block exactly these apps — Instagram (`com.instagram.android`, `com.instagram.lite`), Facebook (`com.facebook.katana`, `com.facebook.lite`), LinkedIn (`com.linkedin.android`), YouTube (`com.google.android.youtube`), TikTok (`com.zhiliaoapp.musically`, `com.ss.android.ugc.trill`, `com.zhiliaoapp.musically.go`), X (`com.twitter.android`) and Reddit (`com.reddit.frontpage`) — and these sites when they are the host, or a subdomain of the host, shown in the address bar of Chrome (`com.android.chrome`) or Samsung Internet (`com.sec.android.app.sbrowser`): `instagram.com`, `facebook.com`, `fb.com`, `linkedin.com`, `youtube.com`, `youtu.be`, `tiktok.com`, `x.com`, `twitter.com`, `reddit.com`, `redd.it`. The lists SHALL be data in one file (`domain/blocker/BlockList.kt`), and the decision for a window SHALL be one pure function `BlockList.decide(packageName, addressBarText, status)` returning `Allow`, `Count(label)` (allowed, and its time is charged) or `Block(label)`.

Any package not in the blocked-app list SHALL be allowed, and these SHALL never be blocked whatever the lists say: phone and dialer apps, SMS and messaging apps (including Messenger `com.facebook.orca`, WhatsApp, Telegram, Signal, Viber), maps and navigation apps, banking apps, system UI and settings, Learn to Unlock itself (`lt.ekdev.learnunlock`, so its own YouTube player (#8) is never blocked) and Laivavedys (`lt.laivavedys.testai`). A `NEVER_BLOCK` set naming the known phone, SMS, messaging, maps, settings and own packages SHALL be checked first in `decide`, and a test SHALL fail when it shares a package with the blocked-app list. The address bar SHALL be read only for the two browsers named above.

The Android `BlockerService` (an AccessibilityService copied from Laivavedys, ADR-0001) SHALL read only the package name of the window in front and the text of the two browsers' address bar views; it MUST NOT store, log or send screen content or URLs. Android-only behaviour, checked by hand on the CI APK: each blocked app and site is closed while the gate is locked; Phone, Messages, WhatsApp, Messenger, Google Maps, a banking app, Settings and Learn to Unlock open normally while it is locked; the onboarding card on the home screen explains how to switch the service on (including "Allow restricted settings" for a sideloaded APK) and opens the system screens for it.

#### Scenario: Blocked apps
- **WHEN** `decide` is called with a locked status and each blocked package, and with an `OPEN` status and `com.instagram.android`, and with an `EMERGENCY` status and `com.instagram.android`
- **THEN** each blocked package gives `Block` with its label (Instagram, Facebook, LinkedIn, YouTube, TikTok, X, Reddit); `OPEN` gives `Count("Instagram")`; `EMERGENCY` gives `Allow`

#### Scenario: Blocked sites in Chrome and Samsung Internet
- **WHEN** `decide` is called with a locked status for `com.android.chrome` with the address bar texts `instagram.com/p/1`, `https://m.facebook.com/`, `WWW.YOUTUBE.COM`, `youtu.be/abc`, `x.com`, `old.reddit.com/r/kotlin`, `www.tiktok.com/@a`, and for `com.sec.android.app.sbrowser` with `https://twitter.com/home`
- **THEN** each gives `Block` with the site's label (Instagram, Facebook, YouTube, YouTube, X, Reddit, TikTok, X)

#### Scenario: Look-alike hosts and searches are not blocked
- **WHEN** `decide` is called with a locked status for `com.android.chrome` with `box.com`, `notinstagram.com`, `instagram.com.example.org/x`, `google.com/search?q=instagram.com`, `instagram`, an empty text and no text
- **THEN** each gives `Allow`

#### Scenario: Other browsers' address bars are not read
- **WHEN** `decide` is called with a locked status for `org.mozilla.firefox` and `lt.ekdev.learnunlock` with the address bar text `instagram.com`
- **THEN** both give `Allow`

#### Scenario: Never-block apps stay open
- **WHEN** `decide` is called with a locked status for every package in `NEVER_BLOCK` (at least `com.google.android.dialer`, `com.samsung.android.dialer`, `com.google.android.apps.messaging`, `com.samsung.android.messaging`, `com.whatsapp`, `com.facebook.orca`, `org.telegram.messenger`, `org.thoughtcrime.securesms`, `com.viber.voip`, `com.google.android.apps.maps`, `com.waze`, `com.android.settings`, `com.android.systemui`, `lt.ekdev.learnunlock`, `lt.laivavedys.testai`) and for an unknown package `lt.example.bank`
- **THEN** each gives `Allow`, and `NEVER_BLOCK` and the blocked-app list have no package in common
