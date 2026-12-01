## ADDED Requirements

### Requirement: FR-16 YouTube lessons play in the app; done at 80 % watched
The app SHALL play a `youtube` lesson's clip inside the app with the YouTube IFrame Player API in the Android system WebView, on a local page loaded with base URL `https://lt.ekdev.learnunlock/` (the app ID, so the player receives it as the HTTP Referer; `origin` and `widget_referrer` set to the same value), from the `https://www.youtube-nocookie.com` host, with `start` = `video_start_s` (0 when null), `end` = `video_end_s` when set, `playsinline` 1, `autoplay` 0 and `fs` 0. The page SHALL be generated only from a video id matching `^[A-Za-z0-9_-]{11}$`, taken from an `https` `media_url` of the forms the backend accepts (FR-03: `youtube.com`, `www.youtube.com` or `m.youtube.com` `/watch` with exactly one `v`, or `youtu.be/<id>`, no port, no user info), and integer clip bounds; any other value MUST NOT produce a page and the lesson SHALL be shown as unavailable. No element SHALL be drawn over any part of the player; the player SHALL keep 16:9 at the largest size that fits the content width and the available height minus the progress line and the button below it (`playerHeightPx(widthPx, maxHeightPx)`), and SHALL be shown only when that height is at least 200 px (else unavailable until it fits again); playback SHALL pause when the app leaves the foreground.

**Lock-down.** The player's view MUST NOT get file or content access, geolocation, mixed content, multiple windows, automatic window opening or permission grants; third-party cookies SHALL be refused for it; a crashed renderer SHALL be handled (`onRenderProcessGone` returns true) so the app survives; and code in `learnApp` MUST NOT add a JavaScript interface or enable web-contents debugging. The `Learn app APK` CI job SHALL fail on the player lock-down check (`scripts/check_player_lockdown.py`, `design.md` §7); what the text check cannot see is covered by code review (security-reviewer).

The app SHALL read progress by evaluating `window.luSample()` in the page about once per second while the lesson is on screen, and SHALL accept a sample only when it decodes as a JSON string holding an object with numeric `t` and `d` in 0–86 400 seconds, an integer `s` in −2..5, `e` absent, null or an integer, and `u` (the player's `getVideoUrl()`) absent, null or a string; other results SHALL be ignored. The sample's video id is the 11-character `v` parameter of `u`; a sample whose video id is present and differs from the lesson's SHALL be ignored and the player paused. A duration `d` of 0 means unknown; a known duration MUST NOT be replaced by 0. A sample's error code SHALL make the video unavailable (2 bad request, 5 player error, 100 not found, 101 and 150 embedding blocked, any other code player error), as SHALL no ready sample (state −1 or higher) within 30 s of the page load (`playerTimedOut(loadedAtMs, nowMs, readySeen)`), a failed page load, or a crashed renderer (which MUST NOT crash the app). A main-frame navigation away from the page SHALL be opened outside the app when it is an `http`/`https` URL with a host and without whitespace, control or bidirectional control characters, and blocked otherwise.

**Watched time** is the total length of the distinct positions inside the clip window covered by steps between two consecutive samples that are both playing (state 1) and 1–3000 ms apart; the clip window is `video_start_s` (or 0) to `video_end_s` capped at the duration when it is known, to `video_end_s` while the duration is unknown, or to the duration when `video_end_s` is null; with no end and no known duration there is no window yet, and a window whose end is not after its start makes the video unavailable. The clip is **watched** when watched time × 5 ≥ window length × 4. Watched positions SHALL be stored in the local store's meta table under `video_watch:<lesson id>` when the clip first becomes watched, when the lesson is closed or marked read, and when the session screen is left, and SHALL be restored when the lesson is shown again.

In today's session (FR-18), marking a `youtube` new lesson read SHALL be refused until its clip is watched or the video is unavailable; an unavailable video SHALL show its reason and a single button that marks the lesson read without watching ("Continue without watching"), which satisfies FR-18's lesson read; no button SHALL send Edgar to YouTube, which the daily gate blocks. A `youtube` lesson opened behind a card SHALL play the same way and can be closed at any time. The player's look and platform behaviour — the Referer accepted by YouTube, nothing over the player, its size in portrait and landscape, pausing in the background, the timeout firing, the renderer crash and links opening outside the app — are checked by hand on the CI APK; the scenarios cover the logic behind them.

The scenarios use #6's `SessionController` test set-up (in-memory store, test clock, zone `Europe/Vilnius`) with the **video store**: #6's standard store where lesson L is a `youtube` lesson with `media_url` `https://www.youtube.com/watch?v=zjkBMFhNj_g`, `video_start_s` 60 and `video_end_s` 300, and "a sample at t" means the action `VideoSample` with the raw value `"{\"t\":t,\"d\":600,\"s\":1,\"e\":null,\"u\":\"https://www.youtube.com/watch?v=zjkBMFhNj_g\"}"` (a JSON string, as `evaluateJavascript` returns it).

#### Scenario: Video ids are taken only from accepted YouTube URLs
- **WHEN** `youTubeVideoId` is given `https://www.youtube.com/watch?v=zjkBMFhNj_g`, `https://youtu.be/zjkBMFhNj_g`, `https://m.youtube.com/watch?v=zjkBMFhNj_g&t=30`, `http://www.youtube.com/watch?v=zjkBMFhNj_g`, `https://vimeo.com/123`, `https://www.youtube.com/watch?v=short`, `https://www.youtube.com/watch?v=aaaaaaaaaaa&v=zjkBMFhNj_g`, `https://evil.example/watch?v=zjkBMFhNj_g` and `https://youtu.be:8443/zjkBMFhNj_g`
- **THEN** the first three return `zjkBMFhNj_g` and the other six return null

#### Scenario: The player page carries the app ID and the clip
- **WHEN** `youTubePlayerHtml` is given the clip of lesson L, the same clip without an end, and a clip whose video id is `abc'+alert(1)` or whose start is −5
- **THEN** the first page contains `videoId:'zjkBMFhNj_g'`, `start:60`, `end:300,`, `autoplay:0`, `fs:0`, `playsinline:1`, `host:'https://www.youtube-nocookie.com'`, `origin:'https://lt.ekdev.learnunlock'` and exactly one `<script src="https://www.youtube.com/iframe_api">`; the second contains `start:60` and no `end:`; the last two return null; and `PLAYER_BASE_URL` is `https://lt.ekdev.learnunlock/`

#### Scenario: Player samples are parsed strictly
- **WHEN** `parsePlayerSample` is given `"{\"t\":61.25,\"d\":300,\"s\":1,\"e\":null}"`, `"{\"t\":10,\"d\":300,\"s\":2,\"e\":150}"`, `null`, the bare object `{"t":1,"d":2,"s":1}` (not inside a string), `"{\"t\":-1,\"d\":300,\"s\":1}"`, `"{\"t\":90000,\"d\":300,\"s\":1}"`, `"{\"t\":1,\"d\":300,\"s\":7}"`, `"{\"t\":\"1\",\"d\":300,\"s\":1}"`, `"not json"` and `"{\"t\":5,\"d\":300,\"s\":1,\"e\":null,\"u\":\"https://www.youtube.com/watch?v=aaaaaaaaaaa\"}"`
- **THEN** the first returns t 61 250 ms, duration 300 000 ms, state 1, no error and no video id; the second returns state 2 with error 150, which `playerErrorReason` maps to embedding blocked; the last returns video id `aaaaaaaaaaa`, and against lesson L's clip (`zjkBMFhNj_g`) `sampleFits` judges it foreign (ignore and pause) while a sample whose `u` holds `zjkBMFhNj_g`, or that has no `u`, fits; every other input returns null

#### Scenario: 80 % of the clip, counted once per position
- **WHEN** `WatchProgress` folds, for the clip 60–300 s and duration 600 s, playing samples at every whole second from 60 to 251; then one more at 252; and separately (a) playing samples 60, 61, 62, then 250, 251, 252 (a seek); (b) 60 to 120 twice (seek back to 60 in between); (c) 60 and 61 playing, 62 paused, 63 and 64 playing; (d) 290 to 310 playing
- **THEN** after 251 the watched time is 191 000 ms and the clip is not watched; after 252 it is 192 000 ms and watched; (a) gives 4 000 ms, (b) 60 000 ms, (c) 2 000 ms and (d) 10 000 ms

#### Scenario: The clip window follows the video
- **WHEN** a clip has no end and the samples report duration 0, then duration 100 s with playing samples every second from 0 to 80, then one more sample reporting duration 0; a clip 60–300 s gets a sample reporting duration 0; and a clip 60–300 s gets a sample reporting duration 50 s
- **THEN** with duration 0 there is no window and the clip is not watched; with duration 100 s the window is 0–100 s and the clip is watched after the sample at 80, and the later duration-0 sample leaves the duration at 100 s; the 60–300 clip with duration 0 has the window 60–300 s and is not unavailable; the 60–300 clip with duration 50 s becomes unavailable with reason bad clip

#### Scenario: The player fits the screen and gives up after 30 s
- **WHEN** `playerHeightPx` is given (width 1080, max height 2000), (2400, 1000), (355, 2000) and (1080, 150); and `playerTimedOut` is given (loaded 0, now 29 999 ms, no ready sample), (0, 30 000, no ready sample) and (0, 60 000, ready sample seen)
- **THEN** the heights are 607, 1000 (the player then 1777 wide: landscape is limited by height), null and null; the timeout results are false, true and false

#### Scenario: Player lock-down guard
- **WHEN** `check_player_lockdown.py` runs on the repository and on fixtures that add `addJavascriptInterface(` to any `learnApp/src` file, import `android.webkit.WebView` in another `androidMain` file, drop `allowFileAccess = false` or `onRenderProcessGone` from the player file, or have no player file
- **THEN** it exits 0 for the repository and 1 for each fixture, naming the file and the rule

#### Scenario: Navigation out of the player
- **WHEN** `playerNavigation` is given `https://www.youtube.com/watch?v=zjkBMFhNj_g`, `HTTPS://Example.org/a`, `intent://scan/#Intent;scheme=zxing;end`, `javascript:alert(1)`, `file:///sdcard/x`, `market://details?id=x` and `https://example.org/‮exe`
- **THEN** the first two are opened outside the app and the other five are blocked

#### Scenario: The video lesson is marked read only after 80 %
- **WHEN** on the video store x1, y1 and x2 are answered right, the lesson-read action is sent, samples at every whole second from 60 to 251 are sent and the lesson-read action is sent again, then a sample at 252 and the lesson-read action at 06:10:00Z
- **THEN** after the reviews the state is lesson L as the new lesson with video media; both early lesson-read actions leave the state unchanged and the stored plan's `lessonReadAtMs` null; after 252 the media shows the clip as watched; after the last action the plan has `lessonReadAtMs` for 06:10:00Z, the meta value `video_watch:<L>` decodes to the single interval 60 000–252 000 ms, and the state is card l2

#### Scenario: A video that cannot play does not block the session
- **WHEN** on the video store, with the reviews settled and lesson L shown, the sample `"{\"t\":0,\"d\":0,\"s\":-1,\"e\":150}"` is sent and then the lesson-read action; and separately the action `VideoUnavailable(TIMEOUT)` is sent and then the lesson-read action
- **THEN** in both cases the lesson's media is unavailable (embedding blocked, timeout) before the lesson-read action, and after it the plan has `lessonReadAtMs` set and the state is card l2

#### Scenario: Watched parts survive leaving the screen
- **WHEN** on the video store, with lesson L shown, samples at every whole second from 60 to 150 are sent, then `LeaveScreen`, and a new controller on the same store opens
- **THEN** the meta value `video_watch:<L>` decodes to 60 000–150 000 ms; the new controller's first state is lesson L whose media reports 90 000 ms watched; and a stored value `garbage` under that key is read as nothing watched

#### Scenario: A video behind a card can be closed at once
- **WHEN** on the video store, after the reviews are settled and lesson L is shown, samples 60 to 252 are sent and L is marked read, card l2 is answered with "gRPC" and Continue is sent, and then the lesson is closed with no sample sent
- **THEN** the state after Continue is lesson L opened from card l2 with video media, and after closing it is card l1

### Requirement: FR-23 Image lessons show their image in the app, with zoom
The app SHALL show an `image` lesson's image above its optional Markdown body, at content width, and on tap in a full-screen viewer with pinch zoom from 1× to 5×, pan, double-tap (1× → 2.5× about the tapped point; any other scale → 1×) and a close button of at least 48 dp outside the image. The image SHALL be loaded only for a lesson of type `image` with status `active` whose `media_url` passes the image URL policy: scheme `https`; a host that, after lowercasing and removing one trailing dot, has at least two labels, every label of letters, digits and hyphens not starting or ending with a hyphen, a last label containing a letter (so no IPv4 form such as `127.1`; bracketed IPv6 is refused), and is not `localhost`, `ts.net`, `local`, `internal`, `lan` or `home.arpa`, nor a name ending in one of them after a dot (a name-based check only: resolved addresses are not checked); no user info, no port other than 443, at most 2048 characters, and no whitespace, control or bidirectional control characters. Any other image lesson SHALL show the text `Strings.imageNotLoaded` and its URL as text, without loading anything.

The image SHALL be fetched with an HTTP client separate from the backend client that sends no `Authorization`, `Cookie` or `Referer` header, follows at most 3 redirects and only to URLs that pass the same policy, accepts only a 200 response with content type `image/png`, `image/jpeg`, `image/webp` or `image/gif`, and refuses a body larger than 10 MiB (by `Content-Length` before reading, or while reading). Decoding SHALL downsample by a power of two until the longer side is at most 2048 px. A failed load SHALL show a short reason (never exception text or the response body) and MUST NOT stop the lesson from being marked read; opening an image lesson and marking it read satisfies FR-18's "lesson read". The viewer's gestures, sizes and dark mode are checked by hand on the CI APK; the scenarios cover the URL policy, the fetch, the downsampling and the zoom maths. The `Learn app APK` CI job SHALL keep #6's media guard and SHALL also fail when code under `learnApp/src/commonMain/` in `ui/markdown/` or `domain/markdown/` mentions `ImageFetcher`, `LessonImageLoader`, `LessonImageView` or `decodeImage`.

#### Scenario: Image URL policy
- **WHEN** `ImagePolicy.check` is given `https://upload.wikimedia.org/a/b.png`, `HTTPS://Example.org/x.png`, `https://example.org:443/x.png`, `http://example.org/x.png`, `https://192.168.1.10/x.png`, `https://[::1]/x.png`, `https://localhost/x.png`, `https://minipc.tail1234.ts.net/x.png`, `https://printer.local/x.png`, `https://user@example.org/x.png`, `https://example.org:8443/x.png`, `https://example/x.png`, a 2049-character https URL, `https://example.org/‮x.png` and `https://example.org/a b.png`, `https://minipc.tail1234.ts.net./x.png` and `https://127.1/x.png`
- **THEN** the first three return true and the other fourteen return false

#### Scenario: Only active image lessons load
- **WHEN** `ImagePolicy.mayLoad` is given an `active` image lesson with `media_url` `https://example.org/d.png`, the same lesson in status `inbox`, and an `active` `text` lesson with that `media_url`
- **THEN** it returns true, false and false

#### Scenario: The image fetch sends nothing personal and stays in bounds
- **WHEN** `ImageFetcher` fetches `https://img.example.org/d.png` from a `MockEngine` that answers (1) 200 `image/png` with 1 024 bytes; (2) 302 to `http://img.example.org/d.png`; (3) 302 to a new `https` path four times in a row; (4) 200 `image/png` with `Content-Length` 10 485 761; (5) 200 `image/png` with a 10 485 761-byte body and no length; (6) 200 `text/html`; (7) 200 `image/svg+xml`; (8) 404; (9) a network error; and separately fetches `http://img.example.org/d.png`
- **THEN** (1) is loaded with the 1 024 bytes and its request carries no `Authorization`, `Cookie` or `Referer` header; (2) fails as a blocked URL after one request; (3) fails as too many redirects after 4 requests; (4) and (5) fail as too large; (6) and (7) as not an image; (8) as an HTTP status; (9) as offline; the `http` URL fails as a blocked URL with no request made

#### Scenario: Large images are downsampled
- **WHEN** `sampleSize` is given 4000 × 3000, 2048 × 1000, 8193 × 100 and 100 000 × 10 with a limit of 2048
- **THEN** it returns 2, 1, 8 and 64

#### Scenario: Zoom stays inside the image
- **WHEN** a square image fits a 1000 × 1000 viewport and `ZoomState` gets a double tap at the centre, a double tap at (0, 0) from 1×, a second double tap, a pinch by 10× from 1×, a pinch by 0.1× from 2×, and a pan of (+2000, 0) at 2×; and an image fitting the same viewport at 1000 × 500 is zoomed to 1.5× and panned by (+1000, +1000)
- **THEN** the results are 2.5× with offset (0, 0); 2.5× with offset (750, 750); 1× with offset (0, 0); 5×; 1× with offset (0, 0); offset x 500 at 2×; and for the wide image offset (250, 0) at 1.5×

#### Scenario: An image lesson is read when opened
- **WHEN** on #6's standard store with lesson L changed to an `active` `image` lesson with `media_url` `https://example.org/d.png` and body `Caption.`, the reviews are settled and the lesson-read action is sent at once
- **THEN** the lesson state before the action has image media that may load and the body `Caption.`; after it the plan has `lessonReadAtMs` set and the state is card l2

#### Scenario: Markdown cannot reach the image loader
- **WHEN** `check_no_remote_media.py` runs on the repository and on fixture folders where `ui/markdown/MarkdownView.kt` mentions `LessonImageLoader` or `domain/markdown/Markdown.kt` mentions `decodeImage`
- **THEN** it exits 0 for the repository and 1 for each fixture, naming the file and the word
