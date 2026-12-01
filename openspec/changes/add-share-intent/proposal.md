# Change: add-share-intent

## Why

The product design lets Edgar send anything he finds to the learning library: share a link from Chrome, YouTube or a newsletter to the app and it becomes a draft lesson in the inbox. The backend side exists since #9 `add-news-pipeline`: `POST /ingest` queues a URL (FR-14) and the worker fetches, scores and drafts it, with hand-sent (`webhook`) items skipping the relevance threshold (FR-13). What is missing is the phone end. Split from backlog #8 (`add-rich-media` keeps the YouTube player and image viewer) because it shares no code with the session or media work.

## What changes

- **Share target (`androidMain`):** a translucent `ShareActivity` with one `ACTION_SEND` `text/plain` filter; reads `EXTRA_TEXT` and `EXTRA_SUBJECT`, hands them to the outbox, finishes as soon as the share is stored; the result toast is shown from the application context when the send ends. `AppGraph` moves to its own file so both activities share one `AppDependencies` (`design.md` §4).
- **Pure parsing (`domain/share/`):** `extractSharedUrl(text)` (first valid http(s) URL, trailing punctuation and unmatched brackets trimmed, no user info, ≤ 2048 chars, no bidi characters, linear scan) and `shareNote(subject, url)` (≤ 500 chars, control characters removed); `ShareQueue` (≤ 50, deduped, JSON in meta); `shareToast(result)`, `shareStatusLines(pending, rejected)`.
- **Outbox (`share/ShareOutbox.kt`):** stores the share, then sends the queue in order to `POST /ingest` through `LearnApi.postIngest` (new method; same client, token and error mapping as #5b); 2xx removes, a refusing 4xx removes and counts, anything transient stops and keeps; one send at a time. Sends on share, at app start and after every successful sync by following `SyncEngine.status` — `SyncEngine` and FR-19 are unchanged.
- **Home:** the sync card shows "Shared links waiting to send" / "Shared links refused" when not zero.
- **Strings** in `Strings.kt`/`Strings.all` (NFR-04).

## Dependencies

#5b `add-app-sync` (Done: `LearnApi`, credentials, `SyncEngine.status`, meta) and #9 `add-news-pipeline` (Done: `POST /ingest`, worker, inbox). It does not depend on #6 in code, but it edits `Strings.kt`, `AppDependencies.kt`, `MainActivity.kt` and the home screen, which #6 and #8 also edit; to avoid conflicts it runs **after #8 `add-rich-media` is merged** (and so after #6), sequentially (orchestrator decision 2026-12-01; backlog #8b).

## Requirement IDs

- FR-12 Share a URL to the app → draft lesson in the inbox — `specs/content/spec.md` (ADDED)
- FR-14, FR-13, FR-19 used as they are (no text change).

## Test seams

- **Pure Kotlin** (`commonTest`): `extractSharedUrl`, `shareNote`, `ShareQueue.add/encode/decode`, `shareToast`, `shareStatusLines`.
- **Outbox over a repository and an HTTP mock:** `ShareOutbox` on #5's in-memory `LocalStore`, a fake `CredentialStore`, a test clock, `LearnApi` over Ktor `MockEngine`, and a `MutableStateFlow<SyncStatus>` for `followSyncs`. Observed: requests (method, URL, headers, body), `ShareResult`/`FlushResult`, the stored `share_outbox` and `share_rejected` meta values.
- **By hand on the CI APK** (task 4's commit message): "Learn to Unlock" appears in the share sheet for a Chrome page and a YouTube video; online the toast says sent and the item shows in `GET /ingest/items` with origin `webhook`; in airplane mode the toast says saved and the sync card shows 1 waiting, which goes to 0 after reconnecting and "Sync now"; sharing a photo does not offer Learn to Unlock; the share activity closes at once and the sharing app is back in front before the toast appears (also with the backend slow or unreachable).

## Out of scope

- Turning shared YouTube links into `youtube` lessons: the pipeline drafts `text` lessons from page text, and a YouTube watch page usually yields too little text (`failed: too little text`). Needs a pipeline change: a "later" backlog line (orchestrator decision 2026-12-01).
- Running the pipeline immediately after a share (the worker runs every 6 h); showing the draft (inbox screen #9c).
- Sharing files or images (`EXTRA_STREAM`), `ACTION_SEND_MULTIPLE`, iOS share extension.
- Backend changes; Laivavedys untouched.

## Changes during implementation

- `AppGraph` was already in its own file (`androidMain/.../AppGraph.kt`, moved by an earlier change), so task 4 only uses it; nothing moves.
- `LearnApi` is now built once in `AppDependencies.create` and shared by `SyncEngine` and `ShareOutbox` (same client, token and error mapping), instead of inline in the engine's constructor.
- The status line for refused links uses `Strings.shareRejectedCount` (as the spec delta's scenario says), not `Strings.shareRejected` (design §2 wording); `shareRejected` is the toast.
- `FlushResult` is `FlushResult(sent, refused, stoppedBy: SaveReason?)` (`NOT_CONFIGURED`, `UNAUTHORIZED` or `OFFLINE`; null when the outbox was emptied); the design did not fix its shape. `ShareOutbox.counts` is a `StateFlow<ShareCounts(pending, rejected)>`, also refreshed when home is shown.
- `submit` calls `onStored` even when it throws (so the share activity always closes); a failing local store gives no toast. `refreshCounts` never throws. A failing credential store counts as not set up.
- `followSyncs` subscribes undispatched (`CoroutineStart.UNDISPATCHED`), so the value it drops is the one current at the call, not whatever is current when the coroutine first runs. The start-up status read by `SyncEngine.start()` can still move `lastSyncAt` from null to the stored time afterwards; that triggers one extra (harmless) flush at start.
- The share theme `Theme.LearnUnlock.Share` (parent `android:Theme.Translucent.NoTitleBar`, no dim, no animation) is the same in `values` and `values-night`; it draws nothing.
- `ShareActivity` also caps `EXTRA_SUBJECT` at 10 000 characters before cleaning, treats a `text/plain; charset=...` type as plain text, and finishes at once when re-created from saved state.

**Approved:** auto (spec-reviewer Ready), 2026-12-01
