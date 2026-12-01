# Design: add-daily-gate-blocker

Builds on #6 `add-session-screen` (`SessionController`, `SessionPlan`, `SessionProgress`, `progressToday()`, monotonic `completedAtMs`, `SnapshotReview.rating/tooFast/answerMode`) and copies the Laivavedys blocker (ADR-0001: `composeApp/.../focus/BlockerService.kt`, `BlockActivity.kt`, `FocusGate*.kt`, `res/xml/focus_blocker.xml`, the manifest entries, the home `FocusCard`). Product rules come from the design doc's "Blocker and unlock rules". Laivavedys is not modified.

## 1. Module layout (added)

```
learnApp/src/commonMain/kotlin/lt/ekdev/learnunlock/
  domain/blocker/BlockList.kt      BLOCKED_APPS, BLOCKED_SITES, BROWSERS (+ address-bar view ids),
                                   OVERLAY_PACKAGES, NEVER_BLOCK, siteOf(text), decide(pkg, text, status) (pure)
  domain/blocker/GateRules.kt      TodaySession, GateInput, GateStatus, GateState, isRealAnswer,
                                   answerWeightHalves, gateOpenedAt, cardsNeedingRealAnswer, topUpHalves,
                                   DailyUsage (+ add/encode/decode), EmergencyUnlock, evaluate (pure)
  domain/session/PracticePicker.kt pick(snapshot, now, zone, size) (pure)
  domain/session/RedoPicker.kt     pick(plan, snapshot, now, zone) (pure)
  session/SessionController.kt     + SessionMode.Daily | Practice | Redo (meta key, plan source)
  blocker/GateController.kt        StateFlow<GateStatus>, refresh, statusAt, reportForegroundUse, flush, startEmergency
  blocker/FocusGate.kt             interface: supported, isEnabled(), openServiceSettings(), openAppInfo()
  ui/blocker/BlockScreen.kt        block screen content (used by BlockActivity)
  ui/blocker/BlockerCard.kt        home card: onboarding when off, gate status when on
  ui/session/SessionCompleteView   + "Earn more time" (practice) button
  App.kt                           Screen.PRACTICE; App(deps, start: StartScreen)
  sqldelight/.../db/Unlock.sq      emergency_unlock table + queries
  sqldelight/.../migrations/1.sqm  CREATE TABLE emergency_unlock (schema 1 → 2)
learnApp/src/androidMain/kotlin/lt/ekdev/learnunlock/
  AppGraph.kt                      moved out of MainActivity.kt, shared with the service and BlockActivity
  blocker/BlockerService.kt        AccessibilityService (port of Laivavedys), thin
  blocker/BlockActivity.kt         ComponentActivity showing BlockScreen, thin
  blocker/AndroidFocusGate.kt      FocusGate on Settings.Secure / settings intents
  res/xml/blocker_service.xml      accessibility config (copy of focus_blocker.xml)
learnApp/src/iosMain/.../blocker/IosFocusGate.kt   stub: supported = false
scripts/check_blocker_logging.py (+ scripts/tests/test_check_blocker_logging.py)   no Log./println in blocker/ folders
```

Decisions live in `domain/` (pure, `commonTest`); `GateController` is tested on the in-memory store with a test clock; the Android classes only measure time, read the window and draw.

**Naming.** Laivavedys's `expect object FocusGate` with a `lateinit` context (`FocusContext`) becomes an ordinary interface injected through `AppDependencies` (`AndroidFocusGate(context)`, `IosFocusGate`), like `CredentialStore`. The iOS side stays a stub exactly as `FocusGate.ios.kt` is; the home card is hidden when `supported` is false.

## 2. The gate (FR-05)

```kotlin
data class TodaySession(
    val date: LocalDate, val startedAt: Instant, val completedAt: Instant?,
    val complete: Boolean, val empty: Boolean, val settled: Int, val total: Int,
    val cardIds: List<String>,            // plan review card ids, then lesson card ids
)
data class GateInput(
    val session: TodaySession?,           // null: no plan stored
    val heldCardIds: Set<String>,         // cards in the snapshot
    val hasActiveContent: Boolean,        // ≥ 1 lesson with status active in the snapshot
    val answers: List<SnapshotReview>,    // all rows; filtered by the rules
    val usage: DailyUsage?,               // meta gate_usage
    val emergencies: List<EmergencyUnlock>,
)
enum class GateState { EMERGENCY, LOCKED_SESSION, LOCKED_REDO, LOCKED_NO_CONTENT, OPEN, OUT_OF_TIME }
data class GateStatus(
    val state: GateState, val settled: Int, val total: Int, val redoCount: Int,
    val unlockedMs: Long, val usedMs: Long, val remainingMs: Long,
    val halvesTowardNext: Int,            // 0..9 ("3.5 of 5 cards")
    val emergencyUntil: Instant?, val emergenciesLeft: Int, val nextEmergencyAt: Instant?,
) { val allowsBlocked get() = state == OPEN || state == EMERGENCY }
object GateRules { fun evaluate(input: GateInput, now: Instant, zone: TimeZone): GateStatus }
```

Order of evaluation: an emergency running at `now` (`startedAt ≤ now < endsAt`) → `EMERGENCY`; else no session for today's local date (`session == null` or `session.date != today`) → `LOCKED_SESSION` 0/0; else not complete → `LOCKED_SESSION` settled/total; else n = `cardsNeedingRealAnswer(...)` > 0 → `LOCKED_REDO` n; else empty plan without active content → `LOCKED_NO_CONTENT`; else `remainingMs > 0` → `OPEN`, otherwise `OUT_OF_TIME`.

**What the session gives the gate.** `GateController.refresh()` takes `progressToday()` (null → no plan) and the stored `session_plan` (for `date`, `startedAtMs`, `completedAtMs`; #6 stamps `completedAtMs` "when a plan … is first found complete", which includes `progressToday()`; task 5 makes sure it does).

**Real answers for the gate (orchestrator decision, 2026-12-01, replacing the proposer's "FR-07 for top-ups only"; Edgar may revert).** The design doc's rules say only real recall counts and answers under 3 s don't, so the gate also needs, for every plan card the store still holds, at least one *real answer* (§3) on today's local date at or after the plan's `startedAt`. FR-18's completion is untouched (the session screen still says "complete"); the gate shows `LOCKED_REDO` with n cards and offers a *redo round* (§6). A card the store no longer holds is exempt, as in FR-18.

**When the gate opened.** `gateOpenedAt` = max(`completedAt`, max over held plan cards of the card's earliest real answer today); empty plan → `startedAt`. Top-ups count answers strictly after it, so redo answers never count toward top-ups.

**The gate opens with 20 minutes** (`DAILY_GATE_MINUTES`). The design doc says the first unlock of the day needs the whole session and "when time runs out, the apps lock again", so completion must buy a budget, not the rest of the day (that would make top-ups pointless). 20 minutes matches one top-up. Open decision 1.

**Empty store.** #6 left this to #7: an empty plan is complete ("Nothing to learn today"). With no active lesson in the store (fresh install, never synced) the gate stays `LOCKED_NO_CONTENT` and the block screen says to set up sync; with active content and nothing due, the empty plan opens the gate. Accepted edge: an empty plan is not stamped (#6), so if a sync later adds a lesson and the session is reopened the plan grows and the gate locks again until it is done — there is something to learn then.

**Day boundary.** Today = `now.toLocalDateTime(zone).date`, zone `TimeZone.currentSystemDefault()` read by the controller on each evaluation. Midnight needs no store read: `statusAt(now)` re-evaluates the cached input, finds the plan's date ≠ today and locks.

**Zone change (accepted edge).** Travelling east or west changes "today" at the next evaluation: flying west can move the local date back, so a plan dated "today" in the old zone no longer matches and the gate locks until a plan for the new local date is built on the next session open; flying east can start a new day early. FR-01 and FR-18 share the same edge (they also use the current zone); usage is keyed by the local date of each report, so a zone change can split or restart a day's usage. Not worth more code for a personal app.

## 3. Counting toward top-ups (FR-06, FR-07)

`isRealAnswer(r)` = `!r.tooFast && (r.answerMode == "choice" || r.hasAnswerText)` — one function for the gate and top-ups. `answerWeightHalves(r)`: not real → 0; `choice` → 1; otherwise 2. `topUpHalves` takes rows with `syncState` queued or synced, local date of `reviewedAt` = today and `reviewedAt > gateOpenedAt` (or `≥ startedAt` for an empty plan), groups them by card and adds each card's **highest** weight once.

**Once per card per day (orchestrator asked for once per round).** Without the cap, Again-requeues (up to 3 answers per card, FR-18) would triple a card's weight. Rows don't record which round they came from, and `PracticePicker` never offers a card answered today, so "once per local day" equals "once per round" for practice and needs no round bookkeeping.

- `unlockedMs = (DAILY_GATE_MINUTES + TOP_UP_MINUTES × (halves / 10)) × 60 000`; `halvesTowardNext = halves % 10`.
- Rejected rows never count (they never reached the server); a row that is counted and later rejected lowers the earned time — `remainingMs` is recomputed and clamped at 0. Rare; accepted.
- The rating does not matter: an honest Again after typing an answer is effortful recall. Typing something before revealing is what is required (design doc: "only real recall counts, meaning typed or spoken answers"). Open decision 4.
- **Store change:** `SnapshotReview.hasAnswerText` = `!answerText.isNullOrBlank()` (matches FR-07's "non-blank"; #6 already stores blank text as null, rows pulled from the server may differ). Store mapping only, no schema change.
- The 70 % "Easy" warning from the design doc is **not** in FR-07's register text and is left out (see proposal, Out of scope).

## 4. Time accounting (FR-06)

**Choice: time counts only while a blocked app or site is in front with the screen on** (as Laivavedys), not wall-clock from the unlock.

| Option | For | Against |
|---|---|---|
| **Foreground time (chosen)** | "20 minutes" means 20 minutes of social media, like Laivavedys, which Edgar already uses; checking a message twice doesn't burn the budget; screen off charges nothing | Needs the service to measure; a crash can lose up to 15 s of charge (in Edgar's favour) |
| Wall-clock window from completion / top-up | Simple, no measuring | Time expires while Edgar does something else, which punishes learning early in the day and pushes him to "use it now" |

- The service measures with `SystemClock.elapsedRealtime()` (monotonic, immune to clock changes) and `PowerManager.isInteractive`, as Laivavedys does, and calls `GateController.reportForegroundUse(ms)` on each 1 s tick and on leaving.
- `DailyUsage(date, usedMs)`; `DailyUsage.add(usage, ms, now, zone)` clamps `ms` to 0..60 000, starts at 0 on a new local date. Kept in memory; written to meta `gate_usage` (JSON) when ≥ 15 s of use have accumulated since the last write and on `flush()` (service leave/unbind/destroy). Read once when the controller starts.
- Reports while `EMERGENCY` (or while the status does not allow blocked apps) are ignored: emergency time is free, and a locked app is closed anyway.
- The 1-minute warning toast and the "Instagram: 14:32 left" toast are kept from Laivavedys, with `Strings`.

## 5. Emergency unlock (FR-08)

**Choice: rolling 7 × 24 h window**, not ISO week. An ISO week resets on Monday, so Sunday night + Monday morning gives 6 in a few hours; a rolling window is a true rate and is just as easy to show ("next one Thu 14:05").

- Wall-clock 5 minutes from the tap (an emergency is for "I need this now"; a foreground budget could be saved and used later). Not charged against the top-up time; not stackable; only offered when the gate does not allow blocked apps.
- Log: table `emergency_unlock(id TEXT PK, started_at INTEGER, ends_at INTEGER, label TEXT)` (epoch ms). Label is the `BlockList` label of what was in front ("Instagram"), never a URL. Not synced to the backend (out of scope).
- Clock moved back: starts later than `now` still count, so moving the clock back cannot free unlocks. Moving it forward can (it also breaks FSRS); accepted.
- **Migration.** Adding a table to `.sq` alone would not reach Edgar's installed database (schema 1). `migrations/1.sqm` creates the table; SQLDelight then reports schema version 2 and `AndroidSqliteDriver` migrates on open. The test creates the schema-1 tables (via `Schema.create` then `DROP TABLE emergency_unlock`), migrates 1 → 2 and uses the table. Hand check: the CI APK installs over the previous one and keeps the session. **SQLDelight migrations are forward-only:** installing an older APK over a schema-2 database fails to open it (Android refuses the downgrade); the fix is to reinstall (losing local, not yet synced data). Deleting the log by downgrading is therefore not a quiet way around the 3-per-week limit, and nothing here is security-sensitive beyond that (for security-reviewer).

## 6. Practice and redo rounds (FR-06, FR-05)

After the gate there is nothing left in today's plan (#6 freezes a completed plan), so top-ups need a card source. **Choice: reuse `SessionController` with `SessionMode.Practice`** rather than a new screen: same card steps, recording, sync and screen (title "Practice"), plan stored under `practice_plan` instead of `session_plan`, built by `PracticePicker` instead of `SessionBuilder`, never extended, and its completion stamps nothing the gate reads. `progressToday()` stays the daily plan's.

`PracticePicker.pick(snapshot, now, zone, size)`: cards of `active` lessons, state ≠ `new` (a new card needs its lesson first), with no counted (queued/synced) answer on today's local date; ordered by `due`, then id; first `size` (5). Reviewing ahead of schedule is fine for FSRS (it accounts for elapsed time). With ~80 seed cards and 20 reviews a day there are enough; when empty, "Nothing left to practise today" — the emergency unlock is the way out.

Practice is offered from the session's complete view ("Earn more time"), from the home blocker card when the gate is passed, and from the block screen when `OUT_OF_TIME`. A finished round or one from another date is replaced on the next open.

**Redo rounds** use the same machinery: `SessionMode.Redo`, meta key `redo_plan`, plan from `RedoPicker.pick(plan, snapshot, now, zone)` = the daily plan's held cards without a real answer today, in plan order (review ids, then lesson card ids). Offered from the session's complete view, the home card and the block screen while `LOCKED_REDO` ("Answer n cards properly"). The round is a normal FR-18 round, so a too-fast or blank answer can "settle" a card there without fixing the gate; reopening redo then picks what is still missing. When nothing is missing the redo state is complete with `nothingToLearn` true.

## 7. Block list and decision (FR-09)

The lists are data in `BlockList.kt` (Laivavedys's maps + TikTok, X, Reddit); editing them in the app is out of scope.

- **Structural never-block:** only packages in `BLOCKED_APPS` and the two browsers' address bars can ever be blocked, so every bank, messenger and map app is allowed without being listed. `NEVER_BLOCK` (dialers, in-call UI incl. `com.android.incallui`, `com.samsung.android.incallui`, `com.android.phone`, SMS, WhatsApp, Messenger, Telegram, Signal, Viber, Google Maps, Waze, Settings, system UI, Learn to Unlock, Laivavedys) is checked first anyway, and a test fails if it shares a package with `BLOCKED_APPS` — a guard against a future list edit.
- `siteOf(text)`: trim, lowercase, drop `scheme://`, drop user info (up to the last `@` before the first `/`, so `instagram.com@example.org` is example.org), cut at `/`, `?`, `#`, `:`, drop one trailing dot (`instagram.com.` is a valid FQDN for the same site); host must equal a blocked domain or end with `.domain`. A search ("instagram") or a query mentioning a domain is not a host match.
- `decide(pkg, text, status)`: `NEVER_BLOCK` → `Allow`; target = `BLOCKED_APPS[pkg]` or (pkg in `BROWSERS`) `siteOf(text)`; no target → `Allow`; `EMERGENCY` → `Free(label)`; `OPEN` → `Count(label)`; else `Block(label)`. `Free` exists so the service keeps the target as `current` and keeps ticking during an emergency (without charging): when the emergency ends, the next tick's `decide` gives `Block` and the app is closed even though no window event arrives. With a plain `Allow` the service would drop the target and an app left open would stay open after the 5 minutes.
- **In-app YouTube (#8)** runs in `lt.ekdev.learnunlock`, which is never blocked; youtube.com in Chrome is.
- Known gaps (Laivavedys has them too): other browsers (Firefox, Edge…) are not read; facebook.com/messages in a browser is blocked (Messenger the app is not); messenger.com is not blocked.

## 8. `GateController`

```kotlin
class GateController(store: LocalStore, session: SessionController, clock: Clock, zoneOf: () -> TimeZone, scope: CoroutineScope) {
    val status: StateFlow<GateStatus>
    suspend fun refresh()                  // snapshot + plan + progressToday + usage + emergencies → input, evaluate
    fun statusAt(now: Instant): GateStatus // pure re-evaluation of the cached input, updates `status`
    fun reportForegroundUse(ms: Long)      // non-suspending; persists via scope
    suspend fun flush()
    suspend fun startEmergency(label: String): Boolean
}
```

Refresh triggers: `AppDependencies.create` (start), each recorded review (the `onReviewRecorded` lambda of both session controllers now also launches `gate.refresh()`), the end of each sync run (collecting `SyncEngine.status`), `startEmergency`, `BlockerService.onServiceConnected`, and `BlockActivity.onResume`. The service calls `statusAt(now)` on every event and tick: no SQL on the main thread. Writes are serialised with a `Mutex`.

## 9. Android service (port of Laivavedys)

Copied with these changes only:

- Lists and the decision come from `BlockList.decide`; the service keeps the Laivavedys mechanics: window-state events, the 1 s tick with the `rootInActiveWindow` fallback, overlay/keyboard filtering, the per-browser last verdict (address bar hidden in full-screen video), `isActivity` to tell switches from dialogs, `GLOBAL_ACTION_HOME` then `BlockActivity` with a 2 s gap.
- `FocusStore` (SharedPreferences) is replaced by `GateController` (`reportForegroundUse`, `statusAt`, `flush`).
- What the service reads: the package name and window class name of window events (class name only to tell an activity switch from a dialog, `isActivity`), the default keyboard package (`Settings.Secure.DEFAULT_INPUT_METHOD`, to ignore the keyboard window), the package of `rootInActiveWindow` (tick fallback), and the text of the two browsers' address-bar views by view id. The address-bar text is read into a local variable, passed to `siteOf`, and dropped; nothing is stored, logged or sent. `scripts/check_blocker_logging.py` (stdlib, tests in `scripts/tests/`, a step in the `Learn app APK` job) fails on `Log.` or `println` in any Kotlin file under a `blocker/` folder of `learnApp/src/`.
- Each tick re-runs `decide` with `statusAt(now)`: `Count` charges the elapsed time, `Free` charges nothing but keeps ticking, `Block` closes the app.
- The service gets its dependencies from `AppGraph.get(applicationContext)` (moved to `androidMain/AppGraph.kt`, `internal`), so it shares the process-wide store and controller with the UI. If the service starts the process first, the once-per-process sync starts too (harmless).
- `BlockActivity`: `excludeFromRecents`, `singleTask`, own task affinity (as Laivavedys), content `BlockScreen(status, label, …)` from `ui/blocker/`; buttons "Open today's session" (`LOCKED_SESSION`), "Answer n cards properly" (`LOCKED_REDO`) or "Earn more time" (`OUT_OF_TIME`) start `MainActivity` with extra `open=session|redo|practice`; "Emergency unlock (5 min)" with the count left or the next time; "Close". `MainActivity` passes the extra to `App(deps, start)`.
- Manifest: `BlockActivity` (`exported=false`) and `BlockerService` (`exported=true`, `permission=BIND_ACCESSIBILITY_SERVICE`, meta-data `@xml/blocker_service`). The xml is Laivavedys's: `typeWindowStateChanged|typeWindowContentChanged`, `flagReportViewIds`, `canRetrieveWindowContent=true`, `notificationTimeout=300`.
- Android resource strings: the manifest needs `@string/blocker_service_label` ("Learn to Unlock: app blocker") and `@string/blocker_service_description` (English; says the service sees only which app is in front and the address bar of Chrome and Samsung Internet, and stores and sends nothing). `learnApp/CLAUDE.md`'s "only resource string is `app_name`" line is updated to name these.
- Both apps can run their blockers at once; the onboarding card suggests switching Laivavedys's lock off to avoid two block screens.
- Sideloaded APK: no Play Accessibility-policy review; Android 13+ needs "Allow restricted settings" in App info first (the onboarding text says so, as Laivavedys's).

## 10. Shared UI

- **Home blocker card** (only when `focusGate.supported`): service off → what it does, the two-step enable instructions (Laivavedys's text in English) and buttons "App info" / "Turn on blocker" (≥ 48 dp); polled every 1 s like Laivavedys's `FocusCard` so it notices the switch. Service on → state line ("Locked until today's session is done: 3 of 5 cards", "4 cards need a real answer", "No learning content yet. Open Settings and sync.", "Open: 14:32 left", "Out of time. 3.5 of 5 cards to +20 min", "Emergency unlock: 4:10 left"), "Earn more time" when the session is complete, and "Emergency unlocks left this week: 2".
- Session complete view: "Answer n cards properly" (→ redo) while `LOCKED_REDO`, otherwise "Earn more time" (→ practice), when `focusGate.supported`.
- Every string in `Strings.kt` + `Strings.all` + `StringsTest` (ASCII); numbers appended outside the constants. `formatMinutes` copied from Laivavedys into `domain/blocker/`.

## 11. Tests

| Seam | Where | Runs |
|---|---|---|
| `BlockList.siteOf`, `decide`, `NEVER_BLOCK` | `commonTest/.../domain/blocker/BlockListTest.kt` | CI `Learn app APK` |
| `GateRules.evaluate`, weights, `DailyUsage` | `commonTest/.../domain/blocker/GateRulesTest.kt` | CI |
| `PracticePicker.pick`, `RedoPicker.pick` | `commonTest/.../domain/session/PracticePickerTest.kt`, `RedoPickerTest.kt` | CI |
| `check_blocker_logging.py` | `scripts/tests/test_check_blocker_logging.py`; the script on the repository in the job | CI `Learn app APK` |
| Migration, `emergency_unlock` round trip, `hasAnswerText` | `commonTest/.../data/local/LocalStoreTest.kt` (+ `MigrationTest.kt`) | CI |
| `SessionController` practice and redo modes | `commonTest/.../session/SessionControllerRoundsTest.kt` | CI |
| `GateController` | `commonTest/.../blocker/GateControllerTest.kt` (in-memory store, test clock, `Europe/Vilnius`) | CI |
| Strings | `StringsTest`, `check_ui_literals.py` | CI |
| Service, BlockActivity, onboarding, real blocking | by hand on the CI APK (list in proposal) | Edgar |

## 12. Size and split

Seven feature tasks, a little larger than #6 (redo mode added). The cut line is clean: tasks 1–6 are commonMain (all scenarios testable, nothing user-visible blocks yet), task 7 is the Android port (CI compile + hand checks). **Split trigger:** if task 7 is not green after 4 CI rounds, or the implementer runs short of context before task 7, split as follows and note it under "Changes during implementation":

- **This change keeps** tasks 1–6 and 8–10: FR-05–FR-08 without their "Android-only behaviour, checked by hand" paragraphs, and FR-09 without its `BlockerService` paragraph and without the "No logging in blocker code" scenario (the lists, `siteOf`, `decide` and `NEVER_BLOCK` stay). The archived spec carries those trimmed texts. The NFR-04 change moves too (the resource strings come with the service).
- **New change `add-blocker-service`** (backlog row 7b, depends on 7): task 7 and `check_blocker_logging.py`; its delta MODIFIES FR-05, FR-06, FR-08 and FR-09 with full text adding back the Android-only paragraphs, FR-09's `BlockerService` paragraph and the logging scenario, and MODIFIES NFR-04.
- **Register:** FR-05–FR-08 go to *Spec* when this change lands; FR-09 stays *Proposed* (change column `add-daily-gate-blocker, add-blocker-service`) until 7b lands, because its never-block guarantee is only enforced on the phone by the service.

## Decisions (proposer and orchestrator, 2026-12-01; Edgar may revert)

1. **Gate opens with 20 minutes** (`DAILY_GATE_MINUTES`), then top-ups. Alternatives: 30/60 minutes, or the rest of the day (top-ups then unused).
2. **Foreground time, not wall-clock**, for gate and top-up minutes (§4).
3. **FR-07 applies to the gate too** (orchestrator, replacing the proposer's "top-ups only"): every held plan card needs a real answer today; missing ones go to a redo round (§2, §6). Alternative: the gate is FR-18's completion as is.
4. **A recall answer counts only with typed text** (blank → 0). Alternative: count blank reveals too.
5. **Emergency: rolling 7 days, wall-clock 5 minutes, not charged, not stackable** (§5).
6. **Empty store keeps the gate locked** (`LOCKED_NO_CONTENT`); nothing due with content opens it.
7. **Practice rounds** of 5 learned cards not answered today, by due time, through `SessionController` practice mode (§6); **redo rounds** for the gate through redo mode.
8. **Usage reports clamped to 60 s each**, persisted every 15 s.
9. **Top-up cap once per card per local day** (equals once per round, §3).
