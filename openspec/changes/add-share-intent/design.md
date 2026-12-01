# Design: add-share-intent

Split from backlog #8 `add-rich-media` (that change keeps the YouTube player and image viewer). Uses #5b's `LearnApi`, `CredentialStore`, `SyncEngine.status` and the meta table, and #9's `POST /ingest` (FR-14) and pipeline (FR-13: items with origin `webhook` skip the relevance threshold and are drafted into the inbox). No backend change.

## 1. Flow

```
Android share sheet ──ACTION_SEND text/plain──▶ ShareActivity (androidMain, no UI)
   EXTRA_TEXT, EXTRA_SUBJECT                      │ deps.shares.submit(text, subject)
                                                  ▼
                         ShareOutbox (commonMain) ── extractSharedUrl / shareNote (pure)
                           │ append to meta `share_outbox` (≤ 50, deduped)
                           │ flush(): POST /ingest {url, note} in order
                           ▼
             ShareActivity finishes right after the outbox write;
             the Toast (applicationContext) follows when the flush returns
backend: ingest_items(origin webhook) → worker (≤ 6 h) → fetch, score, draft → inbox lesson (FR-11)
```

The draft appears in the inbox after the next worker run (up to 6 h); the app's inbox screen is #9c. Nothing on the phone waits for the draft.

## 2. Pure parts (`domain/share/Share.kt`, `commonTest`)

**`extractSharedUrl(text: String?): String?`** — the first valid `http(s)` URL in the shared text. Apps share either a bare URL or "title + URL" (Chrome puts the title in `EXTRA_SUBJECT`; YouTube and others put text and URL in `EXTRA_TEXT`). One forward scan, linear time:

1. Find the next `http://` or `https://` (ASCII case-insensitive) that is at the start of the text or preceded by a character that is not a letter or digit.
2. The candidate runs to the first whitespace, control character, `<`, `>` or `"`.
3. Trim from its end, repeatedly: one of `. , ; : ! ? ' *`; or `)` / `]` while the candidate holds more closing than opening ones of that kind (so `Foo_(bar)` keeps its paren and `(see https://x.org/a)` loses it).
4. Valid when: the authority (between `//` and the first `/`, `?` or `#`) is non-empty, holds no `@`, and its host part is non-empty; the URL is at most 2048 characters; it contains no bidirectional control character. Valid → return it unchanged (the backend canonicalises, FR-14). Invalid → continue scanning after the candidate.

**`shareNote(subject: String?, url: String): String?`** — `EXTRA_SUBJECT` as the ingest `note`: control characters (incl. NUL) become spaces, whitespace runs collapse to one space, trimmed, cut to 500 UTF-16 units without splitting a surrogate pair (≤ 500 code points, the backend's limit); null when blank or equal to the URL. The note is data for the model (SEC-01, already enforced by the pipeline's data blocks).

**`ShareQueue`** (`@Serializable`, `encode`/`decode`; undecodable → empty): items `{id (UUID), url, note, sharedAtMs}` in share order, at most `MAX_PENDING_SHARES` = 50; `add(item)` checks for a duplicate **before** the size: `Duplicate` (same URL string already waiting; the queue is unchanged, even when full), else `Full` (50 waiting; unchanged), else `Added`.

**`shareStatusLines(pending, rejected)`** — `Strings.sharePending` + n when n > 0, `Strings.shareRejected` + n when n > 0, else nothing; shown in #5b's sync card under its own lines (FR-19's `syncStatusLines` is unchanged).

## 3. `ShareOutbox` (`share/ShareOutbox.kt`)

`ShareOutbox(store: LocalStore, api: LearnApi, credentials: CredentialStore, clock: Clock, scope)`:

- `submit(text, subject, onStored: () -> Unit = {}): ShareResult` — extract (none → `NoLink`, nothing stored); add to the queue: `Added` → store; `Duplicate` → nothing to store; `Full` → `flush()` first and, if that freed room, add and store, else return `Full` (so `Full` only means "still full after a send attempt"); call `onStored()` once the outbox write is done (or right away for `NoLink`/`Full`); then `flush()` and map the item's fate: posted with 201 → `Sent`; 200 (`created: false`, the backend already had that canonical URL) → `AlreadyQueued`; rejected → `Rejected`; still waiting → `Saved(reason)` with reason `NOT_CONFIGURED`, `UNAUTHORIZED` or `OFFLINE` (offline, 408, 429, 5xx, bad response).
- `flush(): FlushResult` — under a `Mutex` (one flush at a time; a second caller waits): no credentials → `NotConfigured`, no request; otherwise for each item in order `api.postIngest(creds, url, note)` (`POST <base>/ingest`, bearer token, body `{"url", "note"}` — `note` omitted when null, no other field because the backend forbids unknown fields): `Ok` → remove; `Rejected` (409/422/other 4xx except 401/408/429) → remove and add 1 to meta `share_rejected`; `Unauthorized` → stop; anything else → stop. The queue is written after every item, so a crash mid-flush re-sends at most one item (the backend dedupes by canonical URL, so a re-send is a 200).
- `followSyncs(status: StateFlow<SyncStatus>)` — collects `status.map { it.lastSyncAt }.distinctUntilChanged().drop(1)` in `scope` and calls `flush()` for each non-null value (a successful sync, push-only or full). **Choice:** `drop(1)` skips the value current when following starts, so following never sends by itself; the start-up send is the one explicit `flush()` that `AppDependencies` makes at start. This is "retry on next sync" without touching `SyncEngine` or FR-19's request rules.
- `pending()`, `rejectedCount()` for the status lines; exposed as a `StateFlow` refreshed after each submit/flush.

Never logs or stores exception text, the token or response bodies (#5b rule); `LearnApi`'s existing `call()` already reduces failures to `ApiOutcome` kinds.

**Why a meta JSON list, not a table:** no SQLDelight schema change (the module has no migrations yet; a new table would need a `1.sqm` migration and version bump for installed builds). 50 short items are tiny.

**Why not inside `SyncEngine`:** FR-19's rules list exactly which requests a sync makes; adding `POST /ingest` there would modify FR-19 and its "push-only sync makes no GET" style scenarios. The outbox reacts to the engine's public status instead.

## 4. `ShareActivity` (androidMain, thin)

- Manifest: a separate activity, `exported="true"` with one intent filter: `ACTION_SEND`, `CATEGORY_DEFAULT`, `mimeType="text/plain"`; a translucent no-title theme, `excludeFromRecents="true"`, `noHistory="true"`, `taskAffinity=""` (so finishing it returns to the sharing app, not to the learn app's task). `MainActivity`'s filters are unchanged.
- `onCreate`: anything other than `ACTION_SEND` with `text/plain` → finish. Reads `EXTRA_TEXT` (`getCharSequenceExtra(...)?.toString()`, capped at 100 000 chars before parsing) and `EXTRA_SUBJECT`; ignores `EXTRA_STREAM` and every other extra; launches `AppGraph.get(applicationContext).shares.submit(text, subject, onStored = { runOnUiThread { finish() } })` in the **app** scope (not the activity's), so the activity closes as soon as the share is stored and the send continues after it is gone; when `submit` returns, a `Toast` from `shareToast(result)` (pure: `ShareResult` → a `Strings` constant) is shown with the **application** context on the main thread. No UI, no network call on the main thread, no exception text shown.
- `AppGraph` moves from a private object in `MainActivity.kt` to its own file (`AppGraph.kt`, internal) so both activities share one `AppDependencies`.

**Exposure:** any app on the phone can send text to this activity, as with every share target. The worst it can do is queue URLs: at most 50 waiting, deduped, and each drafted item costs model tokens bounded by the pipeline's per-run and per-day token caps (FR-13). Fetching is SSRF-safe on the backend (SEC-03). Accepted; no per-day share cap (orchestrator decision 2026-12-01).

## 5. Strings (NFR-04, ASCII)

`shareSent` ("Sent - it will be drafted into your inbox"), `shareAlreadyQueued` ("Already sent earlier"), `shareSavedOffline` ("Saved - will send on the next sync"), `shareSavedNoSettings` ("Saved - set up the backend in Settings to send it"), `shareSavedUnauthorized` ("Saved - the backend did not accept the token"), `shareRejected` ("The backend refused this link"), `shareNoLink` ("No web link found in what was shared"), `shareQueueFull` ("Too many links waiting - sync first"), `sharePending` ("Shared links waiting to send:"), `shareRejectedCount` ("Shared links refused:"). All in `Strings.all`.

## Decisions (proposer, confirmed by the orchestrator 2026-12-01; Edgar may revert)

1. **Outbox in meta, flushed on share, at app start and after every successful sync** (follows `SyncEngine.status`), not inside `SyncEngine`.
2. **First valid URL wins**; `EXTRA_SUBJECT` becomes the note.
3. **Separate translucent `ShareActivity`** that closes once the share is stored; the toast comes from the application context when the send ends.
4. **No daily share cap**; the outbox cap (50) and the pipeline token caps bound abuse.
5. **`followSyncs` drops the initial status** (`distinctUntilChanged().drop(1)`); start-up sending is one explicit `flush()`.
