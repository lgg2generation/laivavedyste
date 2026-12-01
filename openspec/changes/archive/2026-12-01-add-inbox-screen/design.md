# Design: add-inbox-screen

Builds on `add-app-sync` (#5b: `LearnApi`, `ApiOutcome`, `CredentialStore`, `SyncEngine.requestSync`, `AppDependencies`), `add-session-screen` (#6: `MarkdownParser`, `markdownItems`, `LinkTargetButton`, `visibleTarget`, `isOpenableLink`) and the backend inbox of `add-news-pipeline` (#9, FR-11) with the digest of `add-news-sources` (#9b, FR-21). No backend change, no new dependency, no schema change.

## 0. Decisions (orchestrator, 2026-12-01; Edgar may revert)

- **Online-only inbox, no queued actions** (§2).
- **A weekly digest offers Archive only**: approving one would add a card-less active lesson, which FR-01 skips.
- **Digest detection in the app** (no `ingest`, no cards, title exactly `Skipped in YYYY-Www`); no backend `digest_week` field.
- **No confirmation and no undo**: the tap is the approval (FR-11); a mistaken archive is fixed through the API.
- **Home badge from the local store** (inbox lessons as of the last full sync), not from the live list.
- **Plain text keeps emoji**: titles, reasons and card text go through a new `safePlainText` that escapes only control, format (incl. bidi) and Hangul filler characters and unpaired surrogates; URLs keep FR-18's stricter `visibleTarget` (§7).
- **Shared-file conflicts with #8** (`App`, `AppDependencies`, `HomeScreen`, `Strings`, `StringsTest`, `LearnApi`, `learnApp/CLAUDE.md`) are reconciled at landing (task 8).
- **Refresh keeps the list on screen**; only the latest load is applied (`loadSeq`).
- **A failed action always returns its entry**, including when credentials are missing at send time (`inboxNotConfigured`); re-insert is idempotent.
- **Line breaks and tabs in plain text are kept** (`safePlainText` does not escape `\n` or `\t`; `\r\n`/`\r` become `\n`).
- **Digest title digits are ASCII `[0-9]`.**
- **Follow-up (backlog "later")**: FR-18 renders lesson body text without bidi/format escaping (inherited from #6); running Markdown text through the same escaping is left to a later change.

## 1. Module layout (added)

```
learnApp/src/commonMain/kotlin/lt/ekdev/learnunlock/
  data/remote/InboxDto.kt          InboxEntryDto, InboxIngestDto, toInboxEntry() (UUID + time checks)
  data/remote/LearnApi.kt          + inbox(), approveInbox(), archiveInbox()   (three small methods)
  domain/inbox/InboxEntry.kt       InboxEntry, InboxCard, InboxIngest, InboxAction,
                                   isWeeklyDigest, inboxActions, inboxRowLines,
                                   inboxCount(snapshot), inboxButtonLabel(count)
  domain/inbox/SafePlainText.kt    safePlainText(text) for model-written plain text (§7)
  domain/inbox/InboxMachine.kt     InboxState, InboxEvent, InboxEffect, reduce (pure)
  inbox/InboxController.kt         runs the machine on LearnApi + CredentialStore, StateFlow
  ui/inbox/InboxScreen.kt          list, rows, reading view, offline/error states
  ui/inbox/InboxCard.kt            home card (count + open button)
  -- small additive edits --
  App.kt                           Screen.INBOX, home slot, count refresh in the existing home effect
  AppDependencies.kt               val inbox: InboxController (last constructor parameter), one line in create()
  ui/HomeScreen.kt                 inboxCard: (@Composable () -> Unit)? = null slot, like blockerCard
  text/Strings.kt                  one contiguous `inbox*` block, also in Strings.all
  data/remote/LearnApi.kt          three methods appended after sessionToday()
  commonTest/.../text/StringsTest.kt  the new names appended to its list
  learnApp/CLAUDE.md               layout lines for domain/inbox/, inbox/, ui/inbox/
```

#8 `add-rich-media` edits `App.kt`, `Strings.kt`, `AppDependencies.kt` and probably `LearnApi.kt` (share → `POST /ingest`), `StringsTest` and `learnApp/CLAUDE.md` in parallel. Keeping this change to new files plus one enum value, one `when` branch, one slot and one string block makes the rebase mechanical: whichever lands second re-applies its few lines.

## 2. Offline: online-only, no queued actions (decision)

Two options were weighed:

| | Online-only (chosen) | Queue actions offline |
|---|---|---|
| Data to read a draft | `GET /inbox` live: body, cards, relevance, reason, source | Would need the ingest info cached locally (new table or meta JSON) — the local store already holds inbox lessons and cards from FR-19's pull, but not relevance, reason or source |
| Semantics | Server answers each tap; 409 is "already handled" | Second queue beside the review queue, replay order, what a later 409 means after the user moved on, how the badge counts queued taps |
| Cost | One controller, no store change | Store migration, sync-engine change (shared with #8's work), more tests |
| Use | Approving is a few taps a week from the sofa, the mini PC is on the tailnet | Approving on a plane |

Inbox review is rare, deliberate admin work and the backend is always on the tailnet, so the inbox is **online-only**: no backend → a clear offline state with "Try again", and a tap that fails comes back with a message. Nothing is queued. The **home badge** comes from the local store (`inboxCount(LocalStore.snapshot())`, lessons with status `inbox` as pulled by the last full sync), so the count shows offline too, and drops after the post-action sync. Edgar can switch to queuing later as its own change.

## 3. Optimistic one-tap actions

The tap is the approval (FR-11 "one tap"): no confirmation dialog, no undo (out of scope). The entry disappears at once; the backend's answer decides whether it stays gone:

| Answer (`ApiOutcome`) | Entry | Message | Counts as a server change |
|---|---|---|---|
| `Ok` (200) | stays gone | — | yes |
| `Rejected` 409 / 404 | stays gone | `inboxAlreadyHandled` | yes (someone/something changed it: the local copy is stale) |
| `Unauthorized` | back in place | `inboxUnauthorized` | no |
| `Offline` (network, timeout, 408) | back in place | `inboxActionOffline` | no |
| `ServerError` (429, 5xx) | back in place | `inboxServerError` | no |
| `Rejected` other, `BadResponse` | back in place | `inboxBadResponse` | no |
| no credentials / credential store throws (no request made) | back in place | `inboxNotConfigured` | no |

Every `Send` ends in exactly one `ActResult` or `ActNoCredentials`, so no entry stays hidden for ever. Re-inserting is idempotent: an id already in the list is not added again.

"Back in place" = inserted into the shown list by the server order key (`createdAt` desc, then `id` desc, the order FR-11 lists), so a rollback never reshuffles the list even if other entries were removed meanwhile.

**Sync after actions.** A full pull after each success would queue several syncs for a burst of taps (`SyncEngine` serialises them, but each pull is five requests). The machine instead keeps `changedSinceSync: Boolean`; when the pending set becomes empty and the flag is set, it emits one `RequestSync` and clears the flag. The full pull then moves an approved lesson to `active` in the local store (FR-19 `replaceContent`), so FR-01's next build can pick it as the new lesson, and an archived one leaves the badge count. The machine does not touch the local store itself.

## 4. The state machine (`domain/inbox/InboxMachine.kt`)

```kotlin
sealed interface InboxPhase {
    data object Loading : InboxPhase                           // first load only
    data object NotConfigured : InboxPhase
    data class Failed(val message: String) : InboxPhase        // offline, 401, 5xx, bad response
    data class Loaded(
        val entries: List<InboxEntry>,
        val readingId: String?,
        val refreshing: Boolean = false,                      // Refresh keeps the entries on screen
    ) : InboxPhase
}

data class Pending(val action: InboxAction, val entry: InboxEntry)

data class InboxState(
    val phase: InboxPhase = InboxPhase.Loading,
    val pending: Map<String, Pending> = emptyMap(),   // lesson id → action in flight
    val message: String? = null,                      // last action's message (a Strings entry)
    val changedSinceSync: Boolean = false,
    val loadSeq: Int = 0,                             // id of the latest load; older LoadResults are dropped
)

sealed interface InboxEvent {
    data object Load : InboxEvent                                    // open, Refresh, Try again; loadSeq + 1
    data class LoadResult(val loadSeq: Int, val outcome: ApiOutcome<List<InboxEntry>>) : InboxEvent
    data class NoCredentials(val loadSeq: Int) : InboxEvent
    data class Open(val id: String) : InboxEvent
    data object Close : InboxEvent
    data class Act(val id: String, val action: InboxAction) : InboxEvent
    data class ActResult(val id: String, val outcome: ApiOutcome<Unit>) : InboxEvent
    data class ActNoCredentials(val id: String) : InboxEvent           // entry back, inboxNotConfigured
    data object DismissMessage : InboxEvent
}

sealed interface InboxEffect {
    data class Fetch(val loadSeq: Int) : InboxEffect
    data class Send(val id: String, val action: InboxAction) : InboxEffect
    data object RequestSync : InboxEffect
}

fun reduce(state: InboxState, event: InboxEvent): Pair<InboxState, List<InboxEffect>>
```

Rules the tests pin down:
- `Act` is ignored unless the phase is `Loaded`, the id is listed, it is not in `pending`, and the action is in `inboxActions(entry)` (so Approve on a digest does nothing).
- `Act` removes the entry, clears `readingId` if it was that entry, adds it to `pending`, emits `Send`.
- `LoadResult(Ok)` filters out ids in `pending` before showing the list; `readingId` is kept only if still listed.
- `ActResult` removes the id from `pending`; a rollback re-inserts only when the phase is `Loaded` (otherwise the next load lists it anyway); `RequestSync` follows §3.
- Pending lives beside the phase, so a reload or a failed reload never loses an action in flight.
- Messages are only `Strings` constants; `ApiOutcome.Rejected.reason` is never shown.
- `Load` from `Loaded` sets `refreshing` and keeps the entries; from any other phase it goes to `Loading`. A `LoadResult`/`NoCredentials` whose `loadSeq` is not the state's is dropped. A failed refresh keeps `Loaded` (entries unchanged, `refreshing` false) and sets `message`; a failed first load goes to `Failed(message)` or `NotConfigured`.
- The phases are exactly `Loading`, `NotConfigured`, `Failed(message)` (offline, 401, 429/5xx, bad response — the message tells which) and `Loaded`.

## 5. Controller (`inbox/InboxController.kt`)

```kotlin
class InboxController(
    private val api: LearnApi,
    private val credentials: CredentialStore,
    private val scope: CoroutineScope,          // the app's process scope
    private val requestSync: () -> Unit,        // { engine.requestSync(pull = true) }
    private val countInbox: suspend () -> Int,  // { inboxCount(store.snapshot()) }
) {
    val state: StateFlow<InboxState>
    val count: StateFlow<Int>                    // home badge
    fun send(event: InboxEvent)                  // UI events: Load, Open, Close, Act, DismissMessage
    suspend fun refreshCount()                   // a failing store keeps the last count
}
```

`send` reduces under a `Mutex` (or on the main-thread scope as the other controllers do), publishes the state and launches each effect in `scope`: `Fetch` loads credentials (`null` or a throwing store → `NoCredentials(loadSeq)`) then calls `api.inbox` and sends `LoadResult(loadSeq, …)`; `Send` loads credentials (`null` or throwing → `ActNoCredentials(id)`, no request) then calls `approveInbox`/`archiveInbox` and sends `ActResult`; `RequestSync` calls the lambda. Credentials are read per request, like `SyncEngine`, so a token changed in Settings is used at once. Results come back as events. A stale `LoadResult` (an older fetch finishing after a newer `Load`) is dropped by `loadSeq`. `refreshCount()` catches store failures (not cancellation) and keeps the last count.

## 6. API and DTOs

```kotlin
suspend fun inbox(creds: Credentials): ApiOutcome<List<InboxEntry>>     // GET /inbox
suspend fun approveInbox(creds: Credentials, id: String): ApiOutcome<Unit> // POST /inbox/{id}/approve
suspend fun archiveInbox(creds: Credentials, id: String): ApiOutcome<Unit> // POST /inbox/{id}/archive
```

They reuse `call()`, so 401/408/429/5xx/redirect handling, timeouts and "no exception text" are the same as for sync. `approveInbox`/`archiveInbox` return `ApiOutcome.BadResponse` without any request when the id is not a canonical lowercase UUID (defence in depth; ids only come from a checked `GET /inbox`), so the machine always gets an answer. The POSTs send no body and no `Content-Type`. The 200 body (`LessonOut`) is not read: the pull that follows brings the lesson.

`InboxEntryDto` mirrors `InboxEntryOut` (`lesson: LessonOutDto`, `cards: List<CardOutDto>`, `ingest: InboxIngestDto?`) with unknown keys ignored (`LearnJson`). `toInboxEntry()` checks `^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$` on lesson and card ids and parses `created_at` with `Instant.parse`; any failure throws `IllegalArgumentException`, which `call()` maps to `BadResponse` for the whole answer. FSRS fields of inbox cards are not kept (they are all `new`).

## 7. Showing untrusted content (SEC-01 on the phone)

Every visible string of a draft is written by the model or comes from a fetched page:
- **Body:** FR-18's parser and `markdownItems` unchanged — no image loading (images show as "not loaded" + alt + target), raw HTML as text, every link with its real target, only `isOpenableLink` targets open. `check_no_remote_media.py` already covers `ui/inbox/`.
- **Title, reason, card prompt/answer/options/explanation:** plain `Text` through `safePlainText`, never parsed as Markdown, never clickable. `safePlainText` walks the text by code point and writes as `\uXXXX` (one escape per UTF-16 unit): every control (Cc) and format (Cf) character — this covers the bidi controls U+200E/F, U+202A–U+202E, U+2066–U+2069, U+061C, the zero-width U+200B–U+200D, U+2060 and U+FEFF; in the supplementary planes it treats U+110BD, U+110CD, U+13430–U+1343F, U+1BCA0–U+1BCA3, U+1D173–U+1D17A and U+E0000–U+E007F (tags) as format characters, because Kotlin common's `CharCategory` sees only single UTF-16 units — the Hangul fillers U+115F, U+1160, U+3164, U+FFA0, and every unpaired surrogate. A valid surrogate pair that is not one of those format code points (emoji, CJK extension, maths letters) is kept as it is, and so is every other visible character (Lithuanian letters, variation selector U+FE0F). Line feeds and tabs are kept (`\r\n` and `\r` become `\n`), so line breaks in reasons and card text show as breaks. Side effect accepted: ZWJ emoji sequences (U+200D) show as their parts with `\u200D` between, and tag-sequence flags lose their tags. `visibleTarget` (FR-18) stays as it is and stays the helper for URLs shown as text (source fallback, link labels), where any non-BMP character is suspicious.
- **Source:** the row shows only the host (lowercased) of an `http(s)` URL, else the escaped URL; the reading view shows the full URL as a `LinkTargetButton`.
- **Length:** list rows cap the title at 2 lines and the reason at 3 lines with ellipsis (UI only); the reading view shows everything in one `LazyColumn`, so a huge digest body scrolls without measuring it all.

## 8. Strings (all in one `inbox*` block, also in `Strings.all`)

`inboxTitle` "Inbox", `inboxRefresh` "Refresh", `inboxTryAgain` "Try again", `inboxApprove` "Approve", `inboxArchive` "Archive", `inboxBack` "Back to the inbox", `inboxOpen` "Open inbox", `inboxDigest` "Weekly digest of skipped items", `inboxAddedByHand` "Added by hand", `inboxRelevance` "Relevance:", `inboxCards` "Cards in this draft:", `inboxCorrectOption` "(answer)", `inboxNoDrafts` "Nothing waiting for review.", `inboxEmpty` "Inbox: nothing waiting", `inboxWaitingOne` "Inbox: 1 draft waiting", `inboxWaitingMany` "Inbox: %d drafts waiting" (formatted by `inboxButtonLabel`), `inboxNotConfigured`, `inboxUnauthorized`, `inboxOffline` "The backend could not be reached. The inbox needs a connection.", `inboxActionOffline` "Could not reach the backend. The draft is back in the list.", `inboxServerError`, `inboxBadResponse`, `inboxAlreadyHandled` "That draft was already handled.". Final wording may change in implementation; the names are what the tests use.

## 9. UI

- `InboxScreen(controller: InboxController, onHome: () -> Unit, onSettings: () -> Unit)`: top row with title, Refresh and Back; message banner (dismissable); `LazyColumn` of rows (row lines + Approve/Archive buttons, each ≥ 48 dp, the row itself opens the reading view); empty list shows `inboxNoDrafts`; Loading shows a spinner; `Failed`/`NotConfigured` show the message and "Try again" (NotConfigured: a "Settings" button calling `onSettings`); while `refreshing` a small progress indicator shows above the list.
- Reading view: one `LazyColumn`: title, row lines, source `LinkTargetButton`, `markdownItems(parse(body))` or the media URL button, cards section, then the action buttons and "Back to the inbox". The system back gesture is not wired (no navigation library); Back is a button, like the session screen.
- Home: `InboxCard(label, onOpen)` in the `inboxCard` slot. The count is `deps.inbox.count`, refreshed by `refreshCount()` in the existing home `LaunchedEffect(screen, status.running)` next to `refreshSummary()`.
