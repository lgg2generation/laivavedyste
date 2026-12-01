# Design: add-rich-media

Builds on `add-session-screen` (#6: `SessionMachine`, `SessionController`, `LessonView`, `LocalStore.lesson(id)`, the Markdown renderer and `scripts/check_no_remote_media.py`). **Implementation starts only after #6 is merged**; names below are #6's as approved and may need a small rename in "Changes during implementation" if #6 changed them while building.

Two kinds of lesson stop being "title + link button" (#6 design §7): `youtube` lessons play inside the app, and `image` lessons show their image with zoom. The share intent (FR-12) is split into `add-share-intent` (#8b) — it touches neither the session nor any media code.

## 1. Module layout (added)

```
learnApp/src/commonMain/kotlin/lt/ekdev/learnunlock/
  domain/media/YouTube.kt          youTubeVideoId, YouTubeClip.from(lesson), youTubePlayerHtml, PLAYER_BASE_URL, playerHeightPx
  domain/media/PlayerSample.kt     PlayerSample, parsePlayerSample(raw), sampleFits, playerTimedOut, UnavailableReason, playerErrorReason
  domain/media/WatchProgress.kt    WatchProgress (watched intervals, fold, isDone), encode/decode
  domain/media/PlayerNavigation.kt playerNavigation(url, isInitialLoad): NavDecision
  domain/media/ImagePolicy.kt      ImagePolicy.check(url), mayLoad(lesson), sampleSize(w, h, maxSide)
  domain/media/ZoomState.kt        ZoomState, transform / doubleTap / clamp (pure)
  media/ImageFetcher.kt            Ktor fetch of image bytes: own client, no auth, manual redirects, caps
  media/LessonImageLoader.kt       interface + default impl = ImageFetcher + decodeImage
  media/DecodeImage.kt             expect fun decodeImage(bytes, maxSide): ImageBitmap?
  ui/media/YouTubeClipPlayer.kt    expect @Composable fun YouTubeClipPlayer(...)
  ui/media/LessonImageView.kt      fit-width image + full-screen zoom viewer (common Compose gestures)
  ui/media/VideoLessonPanel.kt     player + progress text below it + unavailable fallback
learnApp/src/androidMain/kotlin/lt/ekdev/learnunlock/
  ui/media/YouTubeClipPlayer.android.kt   the only file that touches android.webkit
  media/DecodeImage.android.kt            BitmapFactory with bounds + inSampleSize
learnApp/src/iosMain/kotlin/lt/ekdev/learnunlock/
  ui/media/YouTubeClipPlayer.ios.kt       reports Unavailable(NOT_SUPPORTED) at once (iOS later)
  media/DecodeImage.ios.kt                Skia Image.makeFromEncoded → ImageBitmap
scripts/check_no_remote_media.py          extended (§7)
scripts/check_player_lockdown.py          new (§7)
```

The word `WebView` must never appear under `commonMain` — not even in a comment — because #6's guard fails on it. Common code talks about "the player"; only `YouTubeClipPlayer.android.kt` names the Android class.

## 2. YouTube: why a local page in the system WebView

ADR-0001 already fixes the approach (IFrame Player API in a WebView with the app ID as Referer; the native Android Player API was retired in 2023). The YouTube API Services Required Minimum Functionality (RMF, checked 2026-12-01) adds:

| RMF rule | How this design meets it |
|---|---|
| Embedded players must identify the client through the HTTP Referer; WebViews send none by default. For a local HTML page: `loadDataWithBaseURL` with a base URL; the domain is the app ID, scheme `https`, stable across versions | The page is built in memory and loaded with `loadDataWithBaseURL("https://lt.ekdev.learnunlock/", html, "text/html", "utf-8", null)`. `lt.ekdev.learnunlock` is the `applicationId` (debug builds use the same id). `origin` and `widget_referrer` player vars are set to the same base. The page sets `<meta name="referrer" content="strict-origin-when-cross-origin">` so the origin is sent and nothing suppresses it |
| Use the OS-provided web view | `android.webkit.WebView` |
| Viewport ≥ 200 × 200 px; controls fully visible; 16:9 recommended ≥ 480 × 270 | Player keeps 16:9 at the largest size that fits: `playerHeightPx(widthPx, maxHeightPx)` (pure) = `min(widthPx * 9 / 16, maxHeightPx)`, the player width then `height * 16 / 9` (centred); `maxHeightPx` is the screen height available to the lesson minus the progress line and the button below the player, so in landscape the player is limited by height and still nothing overlaps it. A result < 200 px → null → `Unavailable(TOO_SMALL)` instead of a player. Examples: (1080, 2000) → 607; (2400, 1000) → 1000 (1777 wide); (355, 2000) → null |
| No overlays or elements in front of any part of the player; no touch handlers on the player that trigger actions | The player is a plain `AndroidView` in a `Column`; progress text, buttons and the lesson body are **below** it, never in a `Box` over it. No `pointerInput` on the player |
| Autoplay only when > half visible, one at a time | No autoplay at all: `autoplay: 0`, `mediaPlaybackRequiresUserGesture = true`. Edgar taps play |
| No changes to the player beyond the API | Only documented player vars (`start`, `end`, `playsinline`, `rel`, `origin`, `widget_referrer`, `fs`) and API calls (`getCurrentTime`, `getDuration`, `getPlayerState`, `getVideoUrl`, `pauseVideo`) |

**Host:** the player loads from `https://www.youtube-nocookie.com` (the IFrame API's documented `host` option, privacy-enhanced mode) and third-party cookies are refused for the player (`CookieManager.setAcceptThirdPartyCookies(view, false)`). If the hand checks of the player task show that this breaks playback, the documented fallback — `www.youtube.com` with third-party cookies allowed — is applied in that task and recorded under the proposal's "Changes during implementation" (orchestrator decision 2026-12-01); never as a silent change.

**Fullscreen:** `fs: 0` hides the fullscreen button in v1 (fullscreen needs a `WebChromeClient.onShowCustomView` host view and orientation handling; the 16:9 inline player is large enough). Accepted for v1 (orchestrator, 2026-12-01).

### The page (`youTubePlayerHtml(clip)`, pure, tested)

Returns null unless `clip.videoId` matches `^[A-Za-z0-9_-]{11}$` and start/end are non-negative integers with end > start — so nothing from the lesson row can inject markup or script (SEC: the lesson came from the API, but `media_url` is still data). Otherwise a fixed template with exactly these substitutions:

```html
<!DOCTYPE html><html><head>
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="referrer" content="strict-origin-when-cross-origin">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline' https://www.youtube.com https://s.ytimg.com; frame-src https://www.youtube-nocookie.com https://www.youtube.com; style-src 'unsafe-inline'">
<style>html,body{margin:0;height:100%;background:#000}#p{width:100%;height:100%}</style>
</head><body><div id="p"></div>
<script>
var player=null, lastError=null;
function onYouTubeIframeAPIReady(){
  player=new YT.Player('p',{host:'https://www.youtube-nocookie.com',videoId:'VIDEO_ID',
    playerVars:{start:START,END_VAR playsinline:1,rel:0,autoplay:0,fs:0,enablejsapi:1,
      origin:'https://lt.ekdev.learnunlock',widget_referrer:'https://lt.ekdev.learnunlock/'},
    events:{onError:function(e){lastError=e.data;}}});
}
window.luSample=function(){
  if(!player||!player.getCurrentTime){return JSON.stringify({t:0,d:0,s:-2,e:lastError});}
  return JSON.stringify({t:player.getCurrentTime(),d:player.getDuration(),s:player.getPlayerState(),e:lastError,u:player.getVideoUrl()});
};
window.luPause=function(){ if(player&&player.pauseVideo){player.pauseVideo();} };
</script>
<script src="https://www.youtube.com/iframe_api"></script>
</body></html>
```

(`END_VAR` is `end:END,` or empty when the lesson has no end.) The CSP keeps the main frame from loading anything but the IFrame API script and the player frame. If the API's loader needs another script host on the CI APK, the CSP line is widened in a commit that names the host — hand check in task 4.

### Progress without a JavaScript bridge

**Choice: Kotlin polls the page with `evaluateJavascript("window.luSample()")` once per second; there is no `addJavascriptInterface`.** Android exposes an injected interface object to *every* frame, including the third-party player iframe, and to any page the view ends up on; polling from Kotlin exposes nothing. `evaluateJavascript` runs in the main frame (our page) only. The cost — up to 1 s of lag — does not matter for an 80 % rule.

- The poll runs only while the lesson is on screen and the activity is at least STARTED (`LifecycleEventEffect`/`repeatOnLifecycle`); on ON_STOP the platform calls `window.luPause()` (no background playback) and stops polling.
- `evaluateJavascript` hands back the JSON encoding of the returned value: `null`, or a JSON **string** holding our JSON object. `parsePlayerSample(raw: String?): PlayerSample?` (pure) decodes both layers and returns null for anything else: not an object, missing/non-numeric `t`, `d` or `s`, NaN/∞, `t` or `d` outside 0..86 400 s, `s` outside −2..5, `e` present but not an integer, `u` present but not a string or null. A null result is ignored. `t` and `d` are converted to milliseconds (`Long`, rounded); `d` = 0 means the duration is unknown.
- **Wrong video:** `videoId` is the 11-character `v` query parameter of `u` (null when `u` is absent or has none). `sampleFits(sample, clip)` is false when `videoId` is non-null and differs from the clip's id (the end screen or a suggestion started another video); the platform then calls `window.luPause()` and drops the sample, and the machine ignores it too. `rel: 0` keeps suggestions to the same channel, but they still exist.
- `PlayerSample(tMs, durationMs, state, error, videoId)`; states as the IFrame API (−1 unstarted, 0 ended, 1 playing, 2 paused, 3 buffering, 5 cued) plus −2 = API not ready yet.
- `playerErrorReason(error)`: 2 → `BAD_REQUEST`, 5 → `PLAYER_ERROR`, 100 → `NOT_FOUND`, 101 / 150 → `EMBED_BLOCKED`, other non-null → `PLAYER_ERROR`.
- **Not ready in time:** `playerTimedOut(loadedAtMs, nowMs, readySeen)` (pure) is true when no ready sample (`s ≥ −1`) was seen and `nowMs − loadedAtMs ≥ 30 000`; the platform evaluates it on every poll tick and sends `Unavailable(TIMEOUT)` (offline, blocked host). Also `onReceivedError` for the main page or the API script → `Unavailable(OFFLINE)`; `onRenderProcessGone` → return `true` (the app survives), destroy the view, `Unavailable(PLAYER_ERROR)`.

### The 80 % rule (`WatchProgress`, pure)

```kotlin
@Serializable
data class WatchProgress(
    val intervalsMs: List<LongRange-as-pair>,   // merged, sorted, inside the clip
    val lastPlayingMs: Long? = null,            // transient, not encoded
)
fun WatchProgress.fold(sample: PlayerSample, clip: YouTubeClip): WatchProgress
fun WatchProgress.watchedMs(): Long
fun clipWindowMs(clip: YouTubeClip, durationMs: Long?): LongRange?  // start..min(end ?: duration, duration)
fun WatchProgress.isDone(clip, durationMs): Boolean
```

- A step counts when the previous sample and this one are both `PLAYING` (state 1) and `0 < tMs − lastPlayingMs ≤ 3000`: the interval `[last, t]` intersected with the clip window is added and intervals are merged. One poll per second at up to 2× speed gives steps ≤ 2000 ms; 3000 leaves room for jitter. A larger forward jump (a seek), any backward step, or a non-playing sample adds nothing. Every PLAYING sample sets `lastPlayingMs` to its `t` (whether or not its step counted, so playback after a seek counts from the next tick); a sample that is not PLAYING clears it. Samples that fail `sampleFits` change nothing.
- **Clip window:** `start = video_start_s ?: 0`; `end = video_end_s` capped at the duration when the duration is known, `video_end_s` as is while it is unknown, or the duration when the lesson has no end. Duration unknown (0) and no end → no window yet → not done. The machine keeps the last non-zero duration: a later sample with `d` = 0 never replaces a known one. A window with end ≤ start (an end past the real video) → `Unavailable(BAD_CLIP)`.
- **Done** when `watchedMs * 5 >= windowLength * 4` (integer math, no float edge). Watched time counts only once per position (intervals, not a sum of steps), so re-watching one minute five times is one minute, and seeking to the 80 % mark counts nothing.
- **Persisted** under meta key `video_watch:<lessonId>` as `{"intervals":[[a,b],…]}` (when merging leaves more than 500 intervals, the two neighbours with the smallest gap are joined until 500 remain — a tiny over-count, never a loss; a stored value with more than 500 is undecodable → empty). Stored when the done state first flips to true, on `CloseLesson`, on `LessonRead`, and on `LeaveScreen` (the session screen going away — #6's "Home" button or the activity stopping). So leaving mid-video and coming back keeps the watched parts. Not per day: a lesson watched yesterday stays watched.
- The duration is not persisted; the window is recomputed from the first ready sample.

### Navigation out of the player (`playerNavigation`, pure)

The page never navigates. `WebViewClient.shouldOverrideUrlLoading` returns `false` for subframe requests (`request.isForMainFrame` false: the player iframe's own navigation stays inside it) and `true` for every main-frame request after the initial load and hands the URL to `playerNavigation(url)`: `http`/`https` with a host, no whitespace/control/bidi characters → `OPEN_EXTERNALLY` (`LocalUriHandler`/`ACTION_VIEW`, the same path as #6's link buttons; YouTube URLs land in the YouTube app or site, which #7 blocks while the gate is closed — accepted, since the app never offers such a link itself); anything else (`intent:`, `javascript:`, `file:`, `data:`, `market:`) → `BLOCK`. `setSupportMultipleWindows(false)` turns `target=_blank` (the YouTube logo, "Watch on YouTube") into a main-frame navigation, so it lands in the same rule. Custom Tabs were considered: they need `androidx.browser` (a new dependency) and give nothing the browser hand-off does not; the RMF Referer rule for Custom Tabs applies to *embedding* in a Custom Tab, which this design does not do.

### WebView settings (all in `YouTubeClipPlayer.android.kt`, checked by `check_player_lockdown.py`)

`javaScriptEnabled = true` (the IFrame API needs it), `domStorageEnabled = true`, `allowFileAccess = false`, `allowContentAccess = false`, `setGeolocationEnabled(false)`, `mixedContentMode = MIXED_CONTENT_NEVER_ALLOW`, `mediaPlaybackRequiresUserGesture = true`, `setSupportMultipleWindows(false)`, `javaScriptCanOpenWindowsAutomatically = false`, `safeBrowsingEnabled = true` (API 26+), third-party cookies off; no `addJavascriptInterface` anywhere in `learnApp`; no `WebChromeClient` permission grants (`onPermissionRequest` denies). `WebView.setWebContentsDebuggingEnabled` is never called. The view is created per lesson, `destroy()`ed when it leaves composition.

### Session wiring (changes to #6's pure machine)

`SessionState.Lesson` gains `media: LessonMedia`, built by the controller from `store.lesson(id)`:

```kotlin
sealed interface LessonMedia {
    data object None                                          // text, link
    data class Video(val clip: YouTubeClip?, val progress: WatchProgress,
                     val durationMs: Long? = null, val unavailable: UnavailableReason? = null) // clip null → BAD_URL
    data class Image(val url: String?, val mayLoad: Boolean)  // §3
}
```

New `SessionAction`s (time-free, as in #6): `VideoSample(raw: String?)` (the controller parses), `VideoUnavailable(reason)`, `LeaveScreen`. Machine rules:

- `VideoSample` on a `Video` lesson folds into `progress`, sets `durationMs`, and turns a sample with an error into `unavailable`; on any other state it is ignored.
- **Marking the new lesson read** (`LessonRead`, #6) is ignored for a `Video` lesson unless `progress.isDone(...)` or `unavailable != null`. The panel shows "Watched n% of the clip — 80% needed" below the player and enables "I've watched it - start the cards" at done. **Unavailable fallback:** "This video can't play here" with the reason, and only "Continue without watching", which is the same `LessonRead`. There is no "Open on YouTube" button: #7 blocks YouTube's app and site, so it would lead nowhere (orchestrator decision 2026-12-01). Rationale: a lesson that cannot play (offline, embedding disabled by the owner, region block) must not lock the day's session forever once #7 gates on it. "Continue without watching" fully satisfies FR-18's lesson read; #7's gate counts real card answers, so a skipped video gets no extra weighting (orchestrator decision 2026-12-01).
- `Image` lessons and detour lessons (`AFTER_CARD`, `FROM_CARD`) have no extra condition: an image lesson is "read" when Edgar opens it and taps the button (FR-18 as for text).
- New effect `SaveWatch(lessonId, progress)` emitted at the moments listed above; the controller writes the meta key. When the lesson state is entered, the controller reads `video_watch:<id>` so the progress shown starts from what was stored.

The lesson screen keeps #6's single `LazyColumn` for title and body; the player panel sits **above** it as a fixed item (not inside the lazy list, so scrolling never recycles and reloads the view). A youtube or image lesson's `body_md`, when present, renders under the media with #6's Markdown view.

## 3. Images: the phone fetches, under a narrow policy

**Choice: the app fetches the image itself, only for `active` image lessons, only over `https`, with its own HTTP client, no credentials, capped size and pixels.** Options:

| Option | For | Against |
|---|---|---|
| **Phone fetches directly (chosen)** | No backend change; works for any https host; Edgar chose the image when he created the lesson (image lessons come only from `POST /lessons` with his token — the pipeline writes text lessons only and its drafts may not contain images, #9 `draft_errors`) | The image host sees the phone's IP and the time it was opened |
| Proxy through the backend (`GET /lessons/{id}/image`) | Phone talks only to the mini PC; could reuse #9's SSRF-safe fetcher and cache | A new authenticated endpoint that fetches arbitrary URLs on demand (SSRF surface, SEC-03 rules again), backend change in an app change, more to build |
| Download into the backend at creation, serve bytes | Offline-friendly, stable | Storage, migration, upload flow — a feature of its own |

The privacy cost is small (one request to a host Edgar picked, when he opens the lesson, no cookies, no Referer, no token) and the proxy can come later without changing the app's viewer (it would just be another URL). #6's guard stays: Markdown never loads images; only an image lesson's `media_url` does.

`ImagePolicy.check(url): Boolean` (pure) — `https` only (case-insensitive scheme); the host is lowercased and one trailing dot removed before every check (so `minipc.tail1234.ts.net.` is caught); then at least two labels, each LDH (letters, digits, hyphen; not starting or ending with a hyphen), the last label containing a letter (rejects every IPv4 form, e.g. `127.1`, `0x7f.1`; bracketed IPv6 fails LDH), not `localhost`, not ending in `.ts.net` or `.local`; no user info, no port other than 443, at most 2048 characters, no whitespace, control or bidi characters. `ImagePolicy.mayLoad(lesson)` = `lesson.type == "image" && lesson.status == ACTIVE && check(lesson.mediaUrl)`. A lesson that may not load shows "Image not loaded" and the URL as text, with no button (#6's look for Markdown images) — this includes `http` image URLs, which FR-03 still accepts.

**What the policy does not do (decision, proposer 2026-12-01; Edgar may revert):** it is name-based only. A public name that resolves to a LAN or tailnet address (DNS rebinding, a typo'd internal name) is not caught, because the phone does not resolve names before connecting. Accepted because only Edgar's token can create image lessons (`POST /lessons`; the pipeline writes text lessons only), no credentials are sent, and the response must be an image of ≤ 10 MiB. Resolving and checking addresses (a custom OkHttp `Dns`) can be added later.

`ImageFetcher(engine)` (commonMain, Ktor 3, tested with `MockEngine`):

- Its own `HttpClient` — never `LearnApi`'s — with `followRedirects = false`, no default headers, no cookies plugin, connect 10 s / request 30 s timeouts. It sends `Accept: image/png, image/jpeg, image/webp, image/gif` and **no `Authorization`, no `Cookie`, no `Referer`** header.
- Redirects by hand: only 301, 302, 303, 307 and 308 with a `Location` are followed (any other 3xx → `HTTP_STATUS`); at most 3 hops, each `Location` resolved against the current URL and passed through `ImagePolicy.check` again (so a redirect to `http`, an IP or a tailnet name stops the load).
- Response must be 200 with `Content-Type` `image/png|jpeg|webp|gif` (parameters ignored). `Content-Length` > 10 MiB → refused before reading; the body is streamed with `client.prepareGet(url).execute { it.bodyAsChannel() }` (Ktor 3) into a buffer and refused once it passes 10 MiB, so a lying or missing length never loads more than 10 MiB + one read chunk.
- Result: `ImageFetch.Ok(bytes)` or `ImageFetch.Failed(kind)` with `kind` ∈ `BLOCKED_URL, HTTP_STATUS, NOT_AN_IMAGE, TOO_LARGE, TOO_MANY_REDIRECTS, OFFLINE`; no exception text and no URL in the kind.

Decode: `expect fun decodeImage(bytes, maxSide = 2048): ImageBitmap?`. Android reads bounds first (`inJustDecodeBounds`), refuses a zero or > 100 000 px side, picks `inSampleSize = sampleSize(w, h, 2048)` (pure: the smallest power of two that brings the longer side ≤ 2048) and decodes `ARGB_8888`; at most 2048 × 2048 × 4 B = 16 MiB in memory. iOS decodes with Skia (compiled, not shipped). Null → `Failed(NOT_AN_IMAGE)`.

`LessonImageLoader` (interface, `load(url): ImageLoad`) is built in `AppDependencies` from a fetcher on the platform engine (`OkHttp.create()` on Android, a **separate** engine instance from the sync client) and `decodeImage`. Nothing is cached on disk; the decoded bitmap is remembered for the lesson while it is on screen. Offline → "Image unavailable offline" and the lesson can still be marked read. No prefetch during sync (it would contact image hosts in the background) and no cache in v1 (orchestrator, 2026-12-01).

### Zoom (`ZoomState`, pure; `LessonImageView`, common Compose)

The lesson shows the image at content width (aspect kept). Tapping it opens a full-screen dialog with the viewer: pinch to zoom, drag to pan, double-tap to toggle, a ≥ 48 dp close button **outside** the image bounds at the top. Gestures use Compose foundation's `detectTransformGestures` / `detectTapGestures` (common code); the decisions are pure:

- `scale` clamped to 1..5; at scale 1 the offset is 0 (image centred, fit).
- `transform(state, centroid, pan, zoom, viewport, content)`: zoom about the centroid, then add pan, then clamp so no edge of the scaled content moves inside the viewport when the content is larger than it, and the content stays centred on an axis where it is smaller.
- `doubleTap(state, at, ...)`: scale 1 → 2.5 centred on the tapped point (clamped); any other scale → 1.

## 4. Strings (NFR-04, ASCII)

`videoWatchedPercent` ("Watched of the clip (80% needed):", the percentage appended outside the constant as #5b's status lines do, via the pure `videoProgressLine(percent)`), `videoWatchedDone`, `videoMarkWatched` ("I've watched it - start the cards"), `videoUnavailable`, `videoUnavailableReason*` (one per reason), `videoContinueWithout`, `videoTooSmall`, `imageNotLoaded`, `imageUnavailableOffline`, `imageLoading`, `imageOpenViewer` (content description), `imageCloseViewer`, `imageZoomHint`. All in `Strings.all`.

## 5. What #7 gets

`progressToday()` is unchanged: a youtube lesson is "read" when `lessonReadAtMs` is set, which this change allows only after 80 % or when the video cannot play. The plan does not record which: "Continue without watching" satisfies the lesson read in full, and #7's gate rule is about real card answers, so no weighting is needed (orchestrator decision 2026-12-01).

## 6. Tests

| Seam | Where |
|---|---|
| `youTubeVideoId`, `YouTubeClip.from`, `youTubePlayerHtml`, `playerHeightPx(widthPx, maxHeightPx)` | `commonTest/.../domain/media/YouTubeTest.kt` |
| `parsePlayerSample`, `sampleFits`, `playerTimedOut`, `playerErrorReason` | `.../domain/media/PlayerSampleTest.kt` |
| `WatchProgress` fold/isDone/encode/decode | `.../domain/media/WatchProgressTest.kt` |
| `playerNavigation` | `.../domain/media/PlayerNavigationTest.kt` |
| `ImagePolicy`, `sampleSize` | `.../domain/media/ImagePolicyTest.kt` |
| `ZoomState` | `.../domain/media/ZoomStateTest.kt` |
| `ImageFetcher` | `.../media/ImageFetcherTest.kt` (`MockEngine`) |
| Machine + controller (video gate, save/restore, image lesson) | extend #6's `SessionMachineTest` / `SessionControllerTest` |
| Guards | `scripts/tests/test_check_no_remote_media.py` (extended), `scripts/tests/test_check_player_lockdown.py` |
| Player, viewer, RMF look | by hand on the CI APK (task 7) |

## 7. CI guards

- **`check_no_remote_media.py` (extended, deliberately — #6 design §6 allows it):** keeps failing on `AsyncImage`, `coil` and `WebView` anywhere under `learnApp/src/commonMain/`, and additionally fails when a file under `commonMain/.../ui/markdown/` or `commonMain/.../domain/markdown/` mentions `ImageFetcher`, `LessonImageLoader`, `LessonImageView` or `decodeImage` — so the Markdown path can never start loading images through the image lesson code.
- **`check_player_lockdown.py` (new, stdlib, `Learn app APK` job):** fails when (a) any file under `learnApp/src/` contains `addJavascriptInterface`, `@JavascriptInterface` or `setWebContentsDebuggingEnabled`; (b) `android.webkit` is imported anywhere under `learnApp/src/androidMain/` except `ui/media/YouTubeClipPlayer.android.kt`; (c) that file lacks any of `allowFileAccess = false`, `allowContentAccess = false`, `setGeolocationEnabled(false)`, `MIXED_CONTENT_NEVER_ALLOW`, `setSupportMultipleWindows(false)`, `mediaPlaybackRequiresUserGesture = true`, `loadDataWithBaseURL(`, `setAcceptThirdPartyCookies(`, `onRenderProcessGone`; (d) the file is missing. The guard backs FR-16's lock-down clause; what text matching cannot prove (e.g. that `onRenderProcessGone` returns true) is the security reviewer's job. Text checks are crude, but each one fails visibly when a setting is dropped, and the security reviewer reads the file anyway.

## 8. Size and split

Seven feature tasks (§ tasks.md), like #6. The share intent is already split out (#8b `add-share-intent`). **Split trigger:** if the player task (4) is not green after 4 CI rounds, land tasks 1–3 and 5–6 (pure media logic, images) with youtube lessons still showing #6's link button, note it under "Changes during implementation", and move the player to `add-youtube-player`.

## Decisions (proposer, confirmed by the orchestrator 2026-12-01; Edgar may revert)

1. **Polling via `evaluateJavascript`, no JS bridge** (§2).
2. **youtube-nocookie host, third-party cookies off** — the youtube.com fallback with cookies allowed is applied during task 4 only if hand checks show playback fails, and recorded under "Changes during implementation".
3. **No fullscreen in v1** (`fs: 0`).
4. **80 % = distinct watched positions inside the clip**, not the furthest position.
5. **A video that cannot play can be skipped** ("Continue without watching", the only fallback button; no "Open on YouTube") so the gate never locks on a broken video. It satisfies FR-18's lesson read with no extra weighting in #7.
6. **Images fetched by the phone**, https only, active lessons only, no tailnet/LAN/IP host *names* (name-based check only, §3), 10 MiB, 2048 px; no disk cache, no prefetch.
7. **Links out of the player open in the browser/YouTube app** (no Custom Tabs dependency).
