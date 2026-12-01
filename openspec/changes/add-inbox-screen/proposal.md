# Change: add-inbox-screen

## Why

#9 `add-news-pipeline` and #9b `add-news-sources` fill the backend inbox with drafted lessons (FR-13, FR-20) and a weekly digest of skipped items (FR-21), and FR-11 gives the API to approve or archive them — but nothing on the phone can call it, and Edgar chose "admin in the app only" (backlog decisions, 2026-12-01). Until this change, every draft waits in `inbox` for ever and no news lesson ever reaches the deck. This change adds the inbox screen: a list of drafts, a reading view with the draft's cards, and approve / archive in one tap, so a good draft enters the next session after one tap and a sync.

## What changes

- **API client (`data/remote/`):** `LearnApi.inbox(creds)` (`GET /inbox`), `approveInbox(creds, id)` and `archiveInbox(creds, id)` (`POST /inbox/{id}/approve|archive`, no body), with the existing credentials, bearer header, timeouts, no redirects and `ApiOutcome` mapping. Inbox DTOs live in a new `InboxDto.kt`; an entry whose lesson or card id is not a canonical lowercase UUID, or whose `created_at` cannot be parsed, makes the whole answer `BadResponse`, so no server text ever becomes a request path.
- **Inbox domain (`domain/inbox/`, pure):** `InboxEntry` (lesson fields, cards, optional ingest info), `isWeeklyDigest` (no ingest, no cards, title exactly `Skipped in YYYY-Www`), `inboxActions` (digest: Archive only; others: Approve and Archive), `inboxRowLines` (title, source host or "Added by hand" or "Weekly digest", relevance `n/10`, reason, local date), `inboxCount(snapshot)` and `inboxButtonLabel(count)` for the home entry. Model-written titles, reasons and card text are shown as plain text through a new `safePlainText` (control, format incl. bidi, and Hangul filler characters escaped as `\uXXXX`; emoji and other visible characters kept); URLs shown as text keep FR-18's stricter `visibleTarget`.
- **Inbox state machine (`domain/inbox/InboxMachine.kt`, pure):** phases `Loading`, `NotConfigured`, `Failed(message)` (offline, 401, server error or bad response) and `Loaded(entries, readingId, refreshing)`, with the actions in flight, the last message and a load counter beside the phase. One tap applies an action optimistically (the entry leaves the list at once, the reading view closes); success keeps it gone, 409 or 404 keeps it gone with "Already handled", every other failure — including missing credentials when the tap is sent — rolls it back to its place with a message, so no draft stays hidden for ever. Refresh keeps the list on screen and only the latest load is applied. One action per entry at a time; a reload never shows an entry with a pending action. When the last pending action ends and at least one changed the server, the machine emits one `RequestSync` (full pull), so an approved lesson enters the local deck (FR-19) and the badge drops.
- **`inbox/InboxController.kt`:** runs the machine in the app scope (leaving the screen does not cancel a tap) against `LearnApi` and the existing `CredentialStore`; `state: StateFlow<InboxState>`; `requestSync` is `{ engine.requestSync(pull = true) }`.
- **Offline:** the inbox is online-only. With no backend it shows a clear offline state with "Try again"; actions are not queued (`design.md` §2). The home badge reads the local store, so it works offline (as of the last sync).
- **UI (`ui/inbox/`):** list rows with Approve / Archive buttons (≥ 48 dp), a reading view that renders `body_md` with the existing `markdownItems` (no remote images, links show their real target, only `http(s)` opens), the source URL as a `LinkTargetButton`, and the draft's cards as plain text (prompt, answer, options with the right one marked, explanation). Home gets an inbox card with the count ("Inbox: 3 drafts waiting"). `Screen.INBOX` in `App`, `inbox` in `AppDependencies`. Shared files (`App.kt`, `AppDependencies.kt`, `HomeScreen.kt`, `Strings.kt`, `StringsTest.kt`, `data/remote/LearnApi.kt`, `learnApp/CLAUDE.md`) get small additive edits only, because #8 `add-rich-media` changes them in parallel.

## Dependencies

Backlog #6 `add-session-screen` (Markdown parser and `markdownItems`, `LinkTargetButton`, `visibleTarget`) and #9 `add-news-pipeline` (FR-11 inbox API) are *Done*; #9b (FR-21 digest) is *Done*. #5b's `LearnApi`, `CredentialStore` and `SyncEngine` are used unchanged. #8 (FR-12 share → inbox draft) runs in parallel; its drafts appear in this inbox like any other (`ingest` with origin webhook), and no #8 code is needed here.

## Requirement IDs

- FR-22 Inbox screen in the app: review a draft, approve or archive in one tap — `specs/app/spec.md` (ADDED).
- FR-11 (content) is used as it is: this change calls its three routes and relies on its 409/404 rules; no backend change.
- FR-18's Markdown and link rules and FR-19's sync are reused unchanged; NFR-04 applies to the new strings.

## Test seams

- **Pure Kotlin functions** (`commonTest`, JVM): `isWeeklyDigest(entry)`, `inboxActions(entry)`, `inboxRowLines(entry, zone)`, `safePlainText(text)`, `inboxCount(snapshot)`, `inboxButtonLabel(count)`, `InboxMachine.reduce(state, event)`.
- **HTTP client:** `LearnApi.inbox` / `approveInbox` / `archiveInbox` against Ktor's `MockEngine` (`InboxApiTest`): request method, path, headers and body; returned `ApiOutcome`.
- **Controller over the API:** `InboxController` with `LearnApi(MockEngine)`, the existing `FakeCredentialStore`, a test scope and a counting `requestSync` lambda. Observed: `state` values, the requests the engine received, the lambda's call count.
- **CI scripts:** `check_ui_literals.py`, `check_no_remote_media.py` and `StringsTest` on the new files.
- **By hand on the CI APK** (Edgar, listed in task 5's commit message): home inbox card and count, opening a pipeline draft and the weekly digest, Markdown and link buttons, Approve and Archive feel instant, airplane mode shows the offline state and a failed tap comes back, the approved lesson appears in a later session after the sync, 48 dp targets, light and dark mode.

## Out of scope

- Editing a draft (title, body, cards) before approving; choosing its topic; undo after approve or archive.
- Queueing inbox actions offline; caching the inbox list or its ingest info on the phone; push notifications for new drafts.
- Backend changes (a `digest_week` field, paging `GET /inbox`, bulk actions); the web admin (parked).
- YouTube, image and link lesson players and the share intent (#8): non-text drafts show their title and media URL as a link button, as in `LessonView`.
- Laivavedys untouched; no new library dependency.

## Changes during implementation

None yet.

**Approved:** auto (spec-reviewer Ready), 2026-12-01
