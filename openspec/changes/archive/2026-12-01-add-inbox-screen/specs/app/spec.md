## ADDED Requirements

### Requirement: FR-22 Inbox screen in the app: review a draft, approve or archive in one tap
The app SHALL let Edgar review the backend inbox (FR-11) on the phone: list the `inbox` lessons, read one with its cards, and approve or archive it with one tap. The inbox SHALL be loaded with `GET /inbox` and changed with `POST /inbox/{id}/approve` and `POST /inbox/{id}/archive` (no body), through `LearnApi` with the stored credentials (FR-19: bearer token, no redirects followed, no logging); the app MUST NOT hold any other secret for it.

**Reading the answer.** Each entry SHALL keep the lesson's `id`, `topic_id`, `type`, `title`, `body_md`, `media_url`, `source_url` and `created_at`, its cards (`id`, `type`, `prompt`, `answer`, `explanation`, `options`) in the order received, and `ingest` (`url`, `relevance`, `reason`) or null; entries SHALL keep the order of the answer. An answer in which any lesson or card `id` is not a lowercase canonical UUID (`8-4-4-4-12` hex digits), or any `created_at` cannot be parsed, SHALL be `BadResponse` as a whole, so no server value other than a checked UUID is ever placed in a request path.

**Weekly digest.** An entry is a *weekly digest* (FR-21) when its `ingest` is null, it has no cards, and its title is exactly `Skipped in ` followed by `YYYY-Www` (four ASCII digits `[0-9]`, `-W`, two ASCII digits `[0-9]`). A digest SHALL offer Archive only; every other entry SHALL offer Approve and Archive.

**List rows.** A row SHALL show, in order: the title; the source — when the entry has `ingest`, the lowercased host of `ingest.url` if it is an `http` or `https` URL with a host, else the URL itself; without `ingest`, `Strings.inboxDigest` for a digest, else `Strings.inboxAddedByHand`; `Strings.inboxRelevance` with the relevance as `n/10` when `ingest.relevance` is not null; the reason when `ingest.reason` is not blank; and the local date of `created_at` (`yyyy-mm-dd`, device zone). Titles, sources, reasons and card text are model-written or fetched data and SHALL be shown as plain text, never as Markdown or links. Titles, reasons and card text SHALL go through `safePlainText`, which writes as `\uXXXX` (one escape per UTF-16 unit) every control (Cc) and format (Cf) character — including the bidirectional controls and, in the supplementary planes, U+110BD, U+110CD, U+13430–U+1343F, U+1BCA0–U+1BCA3, U+1D173–U+1D17A and the tags U+E0000–U+E007F — the Hangul fillers U+115F, U+1160, U+3164 and U+FFA0, and every unpaired surrogate, and keeps every other character — line feeds (`\n`, with `\r\n` and `\r` turned into `\n`) and tabs are kept as they are, so line breaks in reasons and card text still show — including emoji and other characters outside the Basic Multilingual Plane; a source shown as a URL SHALL go through FR-18's `visibleTarget`.

**Reading a draft.** Opening an entry SHALL show its title, row lines, the source URL as a link button (FR-18 rule: shown with its real target, openable only when `isOpenableLink`), the `body_md` of a `text` lesson rendered by FR-18's Markdown renderer (no remote image loaded, raw HTML shown as text, every link shown with its target) or the `media_url` as a link button for other types, then every card as plain text: prompt, answer, the options of a `multiple_choice` card with the answer marked by `Strings.inboxCorrectOption`, and the explanation. The entry's actions SHALL be at the bottom; closing returns to the list unchanged.

**One tap, optimistic.** An action SHALL be sent on the first tap, with no confirmation. The entry SHALL leave the list (and an open reading view of it SHALL close) before the backend answers. While an entry has an action in flight, further actions on it SHALL be ignored; an Approve on a digest SHALL be ignored. The answer SHALL be handled as follows: 200 — the entry stays gone; 409 or 404 — the entry stays gone and `Strings.inboxAlreadyHandled` is shown; 401 — the entry returns and `Strings.inboxUnauthorized` is shown; a network error, timeout or 408 — the entry returns and `Strings.inboxActionOffline` is shown; 429 or 5xx — the entry returns and `Strings.inboxServerError` is shown; any other answer — the entry returns and `Strings.inboxBadResponse` is shown; no stored credentials (or a failing credential store) when the action is sent — no request is made, the entry returns and `Strings.inboxNotConfigured` is shown. Every action SHALL end in one of these outcomes, so no entry stays hidden for ever. Returning is idempotent: an entry already listed is not added twice. An entry that returns SHALL take its place in the server's order among the entries shown (newest `created_at` first, then `id` descending). When the last action in flight ends and at least one action since the previous sync request was answered 200, 409 or 404, the app SHALL request exactly one full sync (`SyncEngine.requestSync(pull = true)`), so an approved lesson and its cards enter the local deck through FR-19; it SHALL request none when every action failed. Actions SHALL run in the app's process scope, so leaving the inbox does not cancel one.

**Loading and offline.** Opening the inbox, "Refresh" on a loaded list and "Try again" after a failed load SHALL load the list. A refresh of a loaded list SHALL keep its entries on screen until the answer arrives; a failed refresh keeps them and shows the failure's message. Only the answer to the latest load SHALL be applied; an older load that finishes later is ignored. With no stored credentials the screen SHALL show `Strings.inboxNotConfigured` and make no request; a 401 SHALL show `Strings.inboxUnauthorized`; a network error, timeout or 408 SHALL show `Strings.inboxOffline` with no entries and a "Try again" button; 429 or 5xx `Strings.inboxServerError`; a `BadResponse` `Strings.inboxBadResponse`. The inbox is online-only: actions MUST NOT be queued while offline. A loaded list SHALL never show an entry whose action is still in flight. No state, message or `toString()` of the inbox SHALL contain the device token or exception text.

**Home entry.** The home screen SHALL show an inbox card with `inboxButtonLabel(n)`, where `n` is the number of lessons with status `inbox` in the local store (as of the last full sync), refreshed when home is shown and after each sync; the card opens the inbox. New strings come from `Strings` (NFR-04); buttons are at least 48 dp high and the screens use the theme's colours in light and dark mode. The Compose wiring — the home card opening the inbox, the reading view's look, link buttons opening the browser, touch targets, dark mode and the approved lesson appearing in a later session — is checked by hand on the CI APK; the scenarios below cover the logic.

The scenarios use `InboxController` with `LearnApi` on a Ktor `MockEngine`, a `FakeCredentialStore` holding URL `http://minipc.tail1234.ts.net:8000` and a fixed 43-character test token `T`, the test scheduler's scope, zone `Europe/Vilnius` and a counting `requestSync` lambda, with the **standard inbox**: `GET /inbox` answers 200 with, in order, M (manual lesson, `ingest` null, no cards, `created_at` 2026-12-01T11:00Z), P (pipeline draft, `ingest` with `url` `https://Example.com/mcp`, relevance 8, reason `MCP spec change`, 4 cards, the last one `multiple_choice` with options `["stdio", "HTTP+SSE", "gRPC"]` and answer `stdio`, `created_at` 2026-12-01T10:00Z) and D (digest titled `Skipped in 2026-W49`, `ingest` null, no cards, `created_at` 2026-11-30T22:30Z).

#### Scenario: The inbox is loaded with the stored token
- **WHEN** the controller opens on the standard inbox
- **THEN** the engine received exactly one request, `GET http://minipc.tail1234.ts.net:8000/inbox` with `Authorization: Bearer T`; the state is loaded with entries M, P, D in that order, P holding 4 cards in the received order and ingest relevance 8, and no entry being read

#### Scenario: Rows say where a draft came from
- **WHEN** `inboxRowLines` is called for M, P and D with zone `Europe/Vilnius`
- **THEN** P's lines are its title, `example.com`, `Strings.inboxRelevance` with `8/10`, `MCP spec change` and `2026-12-01`; M's are its title, `Strings.inboxAddedByHand` and `2026-12-01` with no relevance line; D's are `Skipped in 2026-W49`, `Strings.inboxDigest` and `2026-12-01` (22:30Z is the next day in Vilnius)

#### Scenario: The weekly digest is recognised and can only be archived
- **WHEN** `isWeeklyDigest` and `inboxActions` are called for D, for D with one card, for D with an `ingest`, for D titled `Skipped in 2026-W49 (2)` and for D titled `Skipped in 2026-49`; and an Approve of D is sent to the controller
- **THEN** only D is a digest and its actions are exactly [Archive]; the others' actions are [Approve, Archive]; the Approve of D sends no request and leaves the state unchanged

#### Scenario: Approve is one tap and the entry leaves at once
- **WHEN** the standard inbox is loaded, the engine is set to suspend `POST` requests, and Approve of P is sent
- **THEN** before the engine answers, the state lists M and D only; the engine received `POST http://minipc.tail1234.ts.net:8000/inbox/<P id>/approve` with `Authorization: Bearer T` and an empty body; after it answers 200 with P as an `active` lesson the state still lists M and D, no message is shown and `requestSync` was called exactly once

#### Scenario: Archive from the reading view
- **WHEN** the standard inbox is loaded, P is opened, and Archive is sent while P is being read, answered 200
- **THEN** right after Archive no entry is being read and the list is M, D; the engine received `POST …/inbox/<P id>/archive`; `requestSync` was called exactly once

#### Scenario: A failed tap puts the draft back
- **WHEN** the standard inbox is loaded and Approve of P is answered, in four separate runs, with a network error, with 500, with 401, and with 422
- **THEN** after each answer the list is M, P, D again (P in its old place) with the message `Strings.inboxActionOffline`, `Strings.inboxServerError`, `Strings.inboxUnauthorized` and `Strings.inboxBadResponse` respectively, and `requestSync` was never called

#### Scenario: A draft already handled elsewhere stays gone
- **WHEN** the standard inbox is loaded and Approve of P is answered 409 `{"detail": "lesson is not in the inbox"}`; separately Archive of M is answered 404
- **THEN** in both runs the entry is not listed afterwards, the message is `Strings.inboxAlreadyHandled`, and `requestSync` was called exactly once

#### Scenario: A double tap sends one request
- **WHEN** the standard inbox is loaded, `POST` requests suspend, and Approve of P is sent twice and then Archive of P once, before the engine answers
- **THEN** the engine received exactly one `POST`, to `…/inbox/<P id>/approve`

#### Scenario: One sync after several taps
- **WHEN** the standard inbox is loaded, `POST` requests suspend, Approve of P and Archive of M are sent, and then the engine answers both with 200; separately, Approve of P is sent and answered 200, and only after that answer Archive of M is sent and fails with a network error
- **THEN** in the first run `requestSync` was called exactly once, after the second answer, and the list is D; in the second run `requestSync` was called exactly once (after P's answer) and the list is M, D with `Strings.inboxActionOffline`

#### Scenario: Reloading does not bring back a draft in flight
- **WHEN** the standard inbox is loaded, `POST` requests suspend, Approve of P is sent, and "Refresh" reloads the list while the backend still returns M, P, D
- **THEN** the reloaded state lists M and D; after the approve is answered 500, the list is M, P, D

#### Scenario: Offline, not configured, token refused
- **WHEN** the controller opens while `GET /inbox` fails with a network error, then "Try again" is sent after the engine answers the standard inbox; separately the controller opens with no stored credentials; separately `GET /inbox` answers 401; separately `GET /inbox` answers 503
- **THEN** the first state is offline with `Strings.inboxOffline` and no entries, and after "Try again" the list is M, P, D; with no credentials the state shows `Strings.inboxNotConfigured` and the engine received no request; the 401 shows `Strings.inboxUnauthorized`; the 503 shows `Strings.inboxServerError`

#### Scenario: An action without credentials puts the draft back
- **WHEN** the standard inbox is loaded, the credential store is then cleared (and, in a second run, made to throw on `load()`), and Approve of P is sent
- **THEN** the engine received no `POST`, the list is M, P, D with the message `Strings.inboxNotConfigured`, and `requestSync` was never called

#### Scenario: Refresh keeps the list and applies only the latest answer
- **WHEN** the standard inbox is loaded, the engine is set to suspend `GET /inbox`, and Refresh is sent twice; the second `GET` is answered with M only and then the first with M, P, D; separately a single Refresh is answered with a network error
- **THEN** while both requests are open the list is still M, P, D; after both answers the list is M (the older answer is ignored); the failed refresh leaves the list M, P, D with the message `Strings.inboxOffline`

#### Scenario: Server ids are checked before they become paths
- **WHEN** `GET /inbox` returns an entry whose lesson id is `../reviews`, an entry whose card id is `ABC`, an entry whose lesson id is an uppercase UUID, and an entry whose `created_at` is `yesterday`, each in a separate run
- **THEN** each load ends with `Strings.inboxBadResponse`, no entries are shown, and the engine received no `POST`

#### Scenario: Model-written text is shown, not obeyed
- **WHEN** an entry's title is `Fix\u202Egnp.exe`, its reason contains `\u200B` (both as Kotlin string escapes), its `ingest.url` is `javascript:alert(1)` and its body is `![x](https://evil.example/x.png) <img src=x onerror=alert(1)>`, and `inboxRowLines` is applied
- **THEN** the title line is `Fix` + the six characters `\u202E` + `gnp.exe`, the reason line shows U+200B as the six characters `\u200B`, the source line is `javascript:alert(1)` (the URL itself: it has no web host) and `isOpenableLink` is false for it; and `MarkdownParser.parse` of the body gives an `Image` inline and the HTML as `Text`, as FR-18 states

#### Scenario: Plain text keeps emoji, escapes hidden characters
- **WHEN** `safePlainText` is given `"Ship it \uD83D\uDE80 \u202Edone"`, `"Kaip įdiegti MCP?"`, `"a\u200Bb\u2066c"`, `"x\uDB40\uDC41y"` (tag U+E0041), `"lone \uD83D end"`, `"\u3164"` and `"a\r\nb\tc\u0007"` (all written as Kotlin string literals)
- **THEN** it returns `"Ship it \uD83D\uDE80 \\u202Edone"` (the rocket kept as its two units, U+202E as the six characters `\u202E`), `"Kaip įdiegti MCP?"` unchanged, `"a\\u200Bb\\u2066c"`, `"x\\uDB40\\uDC41y"`, `"lone \\uD83D end"`, `"\\u3164"` and `"a\nb\tc\\u0007"`; and `visibleTarget` of the first input still escapes the rocket's two units

#### Scenario: Inbox text never holds the token
- **WHEN** loads and actions end with 401, a network error, and a 500 whose body contains `T`
- **THEN** no state's `toString()`, message or row line contains `T`

#### Scenario: Home inbox card
- **WHEN** `inboxCount` is given a snapshot with lessons in status inbox, inbox, active and archived, and `inboxButtonLabel` is called with 0, 1 and 3
- **THEN** `inboxCount` is 2; the labels are `Strings.inboxEmpty`, `Strings.inboxWaitingOne` and `Strings.inboxWaitingMany` with 3
