## ADDED Requirements

### Requirement: FR-12 Share a URL to the app → draft lesson in the inbox
The Android app SHALL accept `ACTION_SEND` shares of type `text/plain` in an activity without its own screen, take the first valid `http`/`https` URL from the shared text (`EXTRA_TEXT`) and send it to the backend's `POST /ingest` (FR-14) with the bearer token of the stored settings, so the news pipeline fetches, scores and drafts it into the inbox (FR-13; hand-sent items skip the relevance threshold). A URL is taken from the first `http://` or `https://` (case-insensitive) that starts the text or follows a character that is not a letter or digit, up to the first whitespace, control character, `<`, `>` or `"`, after trimming trailing `. , ; : ! ? ' *` and trailing `)` or `]` that have no matching opening bracket in the URL; it is valid when it has a non-empty host, no user info, at most 2048 characters and no invisible format character (Unicode category Cf, which includes the bidirectional controls, zero-width characters, U+FEFF and the soft hyphen), else the scan continues. The share's `EXTRA_SUBJECT` SHALL be sent as `note` after control characters and invisible format characters (Cf) become spaces, whitespace runs collapse and the text is trimmed and cut to 500 characters, and omitted when blank or equal to the URL. A share without a valid URL SHALL store and send nothing. At most 30 shares SHALL be accepted into the outbox per local day (device time zone; counted in meta `share_day_count:<yyyy-mm-dd>`); a further share of a URL not already waiting SHALL store and send nothing and report the daily limit, while a URL already waiting is not counted again.

Shares SHALL wait in an outbox in the local store (meta key `share_outbox`), in share order, at most 50, an identical URL string kept once. The outbox SHALL be sent in order when a share arrives, when the app starts and after every successful sync (FR-19's sync status reporting a last-sync time different from the one seen when following started): a 201 or 200 response removes the item, as does any other 2xx or a 2xx whose body the app cannot read (treated as already known); a 409, 422 or other 4xx except 401, 408 and 429 removes it and counts it as refused; a 401, 408, 429, 5xx, unreadable response or network error stops the sending and keeps that item and every later one; without stored settings nothing is sent. Sends MUST NOT run concurrently. The request body SHALL hold only `url` and, when present, `note`. After each share the app SHALL show a short message saying whether the link was sent, was already known to the backend, was saved for later (offline, no settings, or token not accepted), was refused, found no link, hit the daily limit, or did not fit the outbox (reported only when the outbox is still full after a send attempt, and never for a URL already waiting); the share activity SHALL close as soon as it has read the shared text and the message SHALL be shown by the application when the send attempt ends; the home screen's sync card SHALL show the number of links waiting and refused when not zero. The token and exception text MUST NOT appear in any message, in the stored outbox or refused count, or in any result's text form. These Android pieces (the share sheet entry, the activity closing at once, the message arriving afterwards, the sync-card lines on screen, the sends at start and after a sync in the running app) are checked by hand on the CI APK; the scenarios cover the logic behind them.

The scenarios use `ShareOutbox` on #5's in-memory `LocalStore`, a fake `CredentialStore` holding URL `http://minipc.tail1234.ts.net:8000` and token T, a test clock and `LearnApi` over a Ktor `MockEngine`.

#### Scenario: The first web link is taken from shared text
- **WHEN** `extractSharedUrl` is given `Read this: https://example.org/a.`, `(see https://en.wikipedia.org/wiki/Foo_(bar))`, `ftp://x.org/f https://a.example/c`, `https://user:pw@x.org/ then https://ok.example/`, `no link here`, `Title\nhttps://youtu.be/zjkBMFhNj_g?si=abc`, `HTTPS://Example.org/A`, `xhttps://evil.example`, `https://`, `https://example.org/‮exe`, an https URL of 2049 characters, `https://exa\u200Bmple.org/` (a zero-width space), and 100 000 repetitions of `https:`
- **THEN** it returns `https://example.org/a`, `https://en.wikipedia.org/wiki/Foo_(bar)`, `https://a.example/c`, `https://ok.example/`, null, `https://youtu.be/zjkBMFhNj_g?si=abc`, `HTTPS://Example.org/A`, null, null, null, null, null and null, the last within 2 seconds on the CI JVM

#### Scenario: The subject becomes a clean note
- **WHEN** `shareNote` is given the subjects `  Some   title\n`, `a\u0000b`, `a\u200Bb\u202Ec`, 600 `a` characters, `   `, and the URL itself, each with URL `https://example.org/a`
- **THEN** it returns `Some title`, `a b`, `a b c`, 500 `a` characters, null and null

#### Scenario: A share is sent to the ingest webhook
- **WHEN** `submit("MCP update https://www.anthropic.com/news/mcp", "MCP spec change")` is called and the engine answers `POST /ingest` with 201 `{"created": true, "item": {…}}`
- **THEN** the engine received exactly one request, `POST http://minipc.tail1234.ts.net:8000/ingest` with `Authorization: Bearer T` and the JSON body `{"url":"https://www.anthropic.com/news/mcp","note":"MCP spec change"}` (no other field); the result is `Sent`; the outbox is empty

#### Scenario: A link the backend already has
- **WHEN** `submit("https://example.org/a", null)` is answered with 200 `{"created": false, "item": {…}}`
- **THEN** the request body is `{"url":"https://example.org/a"}`, the result is `AlreadyQueued` and the outbox is empty

#### Scenario: Offline shares wait and go out after the next sync
- **WHEN** `submit` is called for `https://a.example/1` and then `https://a.example/2` while the engine throws a network error, then `followSyncs` starts on a `MutableStateFlow<SyncStatus>` whose `lastSyncAt` is null, and that flow is then set to a status with `lastSyncAt` 2026-12-01T07:00:00Z while the engine answers 201
- **THEN** both submits return `Saved(OFFLINE)`, each made one request, and the outbox held both in share order; starting `followSyncs` sends nothing; after the new `lastSyncAt` the engine received `/1` then `/2` and the outbox is empty

#### Scenario: Refused links are dropped and counted, transient errors keep the order
- **WHEN** the outbox holds `/1`, `/2`, `/3` and a flush gets 422 for `/1`, 503 for `/2`; then a second flush gets 201 for `/2` and 401 for `/3`
- **THEN** the first flush sends `/1` and `/2` only and leaves `/2`, `/3` with the refused count 1; the second sends `/2` and `/3` and leaves only `/3`, and the result says the token was not accepted

#### Scenario: Nothing to send without settings or a link
- **WHEN** the credential store holds nothing and `submit("https://example.org/a", null)` is called; and with credentials, `submit("just text", "Title")` is called
- **THEN** the first returns `Saved(NOT_CONFIGURED)` with no request made and one item waiting; the second returns `NoLink`, makes no request and leaves the outbox as it was

#### Scenario: The outbox is bounded and deduplicated
- **WHEN** while offline 50 different URLs are shared (over two local days, so the daily limit does not apply), then on a third day a 51st, then the first one again; then the engine answers 201 and a 52nd URL is shared
- **THEN** the 51st makes one send attempt (for the first waiting item), returns `Full` and is not stored; sharing the first URL again returns `Saved(OFFLINE)`, not `Full`, and leaves 50 items with that URL once; the 52nd share's send attempt empties the outbox and it returns `Sent`

#### Scenario: One send at a time
- **WHEN** one item waits and two `flush()` calls start concurrently against an engine that suspends before answering 201
- **THEN** the engine receives exactly one `POST /ingest` for that URL

#### Scenario: A damaged outbox is not fatal
- **WHEN** the meta value `share_outbox` is `garbage` and `submit("https://example.org/a", null)` is called while offline
- **THEN** the result is `Saved(OFFLINE)` and the stored outbox decodes to exactly that one item

#### Scenario: The token stays out of stored and shown text
- **WHEN** the outbox holds `/1` and `/2`, a flush gets 500 for `/1` with a body containing T; then a flush gets 422 with a body containing T for `/1` and a network error for `/2`; and `submit` returns its result
- **THEN** the stored `share_outbox` and `share_rejected` meta values, every `ShareResult.toString()` and `FlushResult.toString()`, and the message string do not contain T

#### Scenario: Share messages and status lines
- **WHEN** `shareToast` is given each `ShareResult`, and `shareStatusLines` is given (2 waiting, 1 refused) and (0, 0)
- **THEN** each result maps to its own `Strings` constant (`shareSent`, `shareAlreadyQueued`, `shareSavedOffline`, `shareSavedNoSettings`, `shareSavedUnauthorized`, `shareRejected`, `shareNoLink`, `shareQueueFull`, `shareDailyLimit`), none containing T; the first lines are `Strings.sharePending` with 2 and `Strings.shareRejectedCount` with 1, the second is empty

#### Scenario: At most 30 shares a day
- **WHEN** while offline, with the device zone Europe/Vilnius, 30 different URLs are shared on 2026-12-01; then a 31st; then the first URL again; then the 31st again at 2026-12-01T22:30:00Z (00:30 on 2026-12-02 local)
- **THEN** the first 30 return `Saved(OFFLINE)` and meta `share_day_count:2026-12-01` is `30`; the 31st returns `DailyLimit`, makes no request and is not stored; the first URL again returns `Saved(OFFLINE)` and the count stays `30`; on the new day the 31st returns `Saved(OFFLINE)`, `share_day_count:2026-12-02` is `1` and the previous day's key is gone

#### Scenario: A 2xx the app cannot read does not block the outbox
- **WHEN** `submit("https://example.org/a", null)` is answered with 201 and the body `not json`
- **THEN** the result is `AlreadyQueued` and the outbox is empty
