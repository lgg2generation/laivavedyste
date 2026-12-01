# Change: add-rich-media

## Why

The product design's content types include YouTube clips and images (diagrams), and FR-03 already stores them: `youtube` lessons with `media_url` and optional `video_start_s`/`video_end_s`, `image` lessons with `media_url`. After #6 `add-session-screen` such a lesson shows only its title and a link button, and following the link sends Edgar to the YouTube app — one of the apps the daily gate (#7) will block. This change plays YouTube clips inside the app (ADR-0001: IFrame Player API in a WebView with the app ID as Referer) and counts the lesson as done at 80 % watched (FR-16), and shows image lessons with zoom (FR-23).

The share intent of backlog #8 (FR-12) is split out as #8b `add-share-intent`: it touches no session or media code and keeps this change at #6's size.

## What changes

- **YouTube player (FR-16):** a local HTML page (pure builder `youTubePlayerHtml`, validated id and clip bounds) loaded into the system WebView with `loadDataWithBaseURL("https://lt.ekdev.learnunlock/", …)` so the player gets the app ID as Referer (YouTube RMF), `youtube-nocookie.com` host, no autoplay, no fullscreen button, nothing drawn over the player, paused when the app leaves the foreground. Lives in `androidMain` behind `expect fun YouTubeClipPlayer` (iOS actual reports "unavailable"); `commonMain` never names the WebView, so #6's guard keeps passing (`design.md` §2).
- **Progress without a JS bridge:** Kotlin evaluates `window.luSample()` once per second; pure `parsePlayerSample` and `WatchProgress` decide. Watched time = distinct positions in the clip covered by normal playback (seeks count nothing), done at ≥ 80 % (integer math). Stored in meta `video_watch:<lessonId>` and restored.
- **Player lock-down:** no `addJavascriptInterface`, no file/content access, no geolocation, no mixed content, no multiple windows, third-party cookies off, renderer crash survives; every navigation out of the page opens outside the app (http/https) or is blocked (pure `playerNavigation`). New CI guard `scripts/check_player_lockdown.py` (also requires `onRenderProcessGone`); samples carry the player's video URL so a different video (end-screen suggestion) is ignored and paused.
- **Session (FR-18 used, not changed in text):** #6's machine gains `LessonMedia` on the lesson state and actions `VideoSample`, `VideoUnavailable`, `LeaveScreen`; marking a youtube new lesson read is refused until the clip is watched or the video is unavailable ("Continue without watching"), so a broken video never locks the session; that button satisfies FR-18's lesson read in full (no weighting in #7) and is the only fallback — no "Open on YouTube", since #7 blocks YouTube.
- **Images (FR-23):** the phone fetches the image itself (decision and alternatives in `design.md` §3) — only `active` image lessons, `https` only, no IP literals or tailnet/LAN host names (name-based check, not resolved addresses — accepted since only Edgar's token creates image lessons), own Ktor client with no `Authorization`/`Cookie`/`Referer`, manual redirects re-checked (≤ 3), image content types only, 10 MiB cap, decoded at ≤ 2048 px (`expect fun decodeImage`). Fit-width image plus full-screen viewer with pinch/pan/double-tap from pure `ZoomState`. #6's media guard is extended so the Markdown code can never reach the image loader.
- **Strings** for the player, fallback and viewer in `Strings.kt`/`Strings.all` (NFR-04).

## Dependencies

**Implementation starts only after #6 `add-session-screen` is merged** (it builds on `SessionMachine`, `SessionController`, `LessonView`, `LocalStore.lesson(id)` and `check_no_remote_media.py`, which exist only in #6's branch). If #6 renamed any of these while building, the implementer notes the rename under "Changes during implementation". #7 `add-daily-gate-blocker` reads `progressToday()` unchanged.

## Requirement IDs

- FR-16 YouTube lessons play in the app (IFrame API in a WebView); done at 80 % watched — `specs/content/spec.md` (ADDED)
- FR-23 Image lessons show their image in the app, with zoom — `specs/content/spec.md` (ADDED; new ID in the register, *Planned*)
- FR-18 and FR-03 are used as they are: FR-18's "marked read by Edgar" gets a precondition for youtube lessons defined in FR-16; no FR-18 sentence changes.

## Test seams

- **Pure Kotlin** (`commonTest`): `youTubeVideoId`, `YouTubeClip.from(lesson)`, `youTubePlayerHtml(clip)`, `PLAYER_BASE_URL`, `playerHeightPx(widthPx, maxHeightPx)`, `parsePlayerSample(raw)`, `sampleFits`, `playerTimedOut`, `playerErrorReason(code)`, `WatchProgress.fold/watchedMs/isDone/encode/decode`, `clipWindowMs`, `playerNavigation(url)`, `ImagePolicy.check/mayLoad`, `sampleSize`, `ZoomState.transform/doubleTap`.
- **HTTP client over `MockEngine`:** `ImageFetcher.fetch(url)` — requests made, their headers, the result kind.
- **Controller over a repository:** #6's `SessionController` on the in-memory `LocalStore` with a test clock; observed: `state`, the stored `session_plan`, meta `video_watch:<id>`.
- **Scripts** (pytest on fixtures, run on the repo in the `Learn app APK` job): `check_no_remote_media.py` (extended), `check_player_lockdown.py`.
- **By hand on the CI APK** (task 7's commit message): a youtube lesson plays from 60 s and stops at 300 s; the progress line under the player rises and the button enables at 80 %; nothing overlaps the player; the YouTube logo opens outside the app; leaving the app pauses the video; airplane mode shows the unavailable fallback (reason + "Continue without watching" only) within 30 s; an image lesson loads, opens full screen, pinch/pan/double-tap work, close button ≥ 48 dp; light and dark mode.

## Out of scope

- Share intent → inbox (FR-12): #8b `add-share-intent`.
- Shared or polled YouTube links becoming `youtube` lessons in the pipeline (the pipeline writes `text` lessons only; #9b's feed-summary fallback covers polled videos).
- Fullscreen video, Picture-in-Picture, background playback, captions settings, playback speed UI (the player's own menu stays).
- `http` image URLs (FR-03 accepts them; the app shows "Image not loaded" and the URL). Image proxy or disk cache, prefetching media during sync, image lessons in the inbox screen (#9c), images inside Markdown (still never loaded).
- iOS player and image decoding beyond compiling (iOS later).
- Weighting a skipped (unavailable) video in the gate: none (orchestrator decision 2026-12-01; #7's gate counts card answers).
- Laivavedys and `backend/` untouched.

## Changes during implementation

- **Names from #6/#7 as they landed:** the machine takes `SessionEvent`s (the UI's `SessionAction`s are mapped by the controller), and lessons travel as `LessonInfo`. So `LessonInfo` gained `media: LessonMedia` (default `None`), built by the controller's `lessonInfo()` from the stored lesson (with the stored `video_watch:<id>`), and `SessionState.Lesson` gained `media` defaulting to `lesson.media`; detours and lessons opened from a card get their media the same way. New events `VideoSample(sample)` (parsed by the controller from `SessionAction.VideoSample(raw)`; an unparsable raw value is dropped before the machine), `VideoUnavailable`, `LeaveScreen`; new effect `SaveWatch`.
- **Domain stays free of `data/`:** `YouTubeClip.from(mediaUrl, videoStartS, videoEndS)` and `ImagePolicy.mayLoad(type, status, mediaUrl)` take the lesson's fields instead of the stored lesson.
- **`VideoWatch`** (clip, progress, last known duration, unavailable reason) holds design §2's `LessonMedia.Video` fields and the pure sample rule (`onSample`); `LessonMedia.Video(watch)` wraps it. `WatchProgress` keeps spans as `WatchedSpan(startMs, endMs)`. The parser and the encoding use `JsonElement` (no `@Serializable` class).
- **`playerNavigation(url)`** has no `isInitialLoad` argument: `loadDataWithBaseURL` never reaches `shouldOverrideUrlLoading`. It reuses #6's `isOpenableLink` (which also refuses user info and non-ASCII hosts).
- **`YouTubeClipPlayer`** gained `onBackground`, called on `ON_STOP` after pausing; the panel sends `LeaveScreen` for it, so the activity stopping stores watched parts (design §2 "LeaveScreen"). The session screen also sends `LeaveScreen` when it leaves composition. The lifecycle comes from the activity found through `LocalContext` (no new lifecycle-compose dependency); the 30 s timeout restarts at `ON_START` while no ready sample was seen.
- **A lesson whose clip bounds fail the page builder** (end ≤ start, negative start) is `BAD_CLIP` when the controller builds its media, before any player is shown.
- **Strings:** besides design §4, one short reason per image failure kind (`imageFailed*`), since the spec asks for a short reason on a failed load.
- **iOS `decodeImage`** refuses images with a side over 2048 px instead of downsampling (iOS is compiled, not shipped).
- **Player panel layout:** in a video lesson the title and body are in the lazy list below the panel (the panel's height goes to the player); the 128 dp below the player hold the progress line and the button.
- **After review (code-reviewer, security-reviewer, 2026-12-01):**
  - **Each clip gets its own player view.** `YouTubeClipPlayer` is keyed by the clip, and the session screen keys `LessonView` by lesson id and purpose. Back-to-back video lessons therefore get a fresh view instead of the previous lesson's destroyed one.
  - **Any main-frame page start after the initial load stops the page** (`onPageStarted`) and makes the video unavailable (`PLAYER_ERROR`). The first start is our `loadDataWithBaseURL`; its reported URL differs between WebView versions, so it is not compared.
  - **The CSP `frame-src` allows only `https://www.youtube-nocookie.com`.** Design §2 also listed `www.youtube.com`; the documented youtube.com fallback would widen it again in its own commit.
  - **`TOO_SMALL` is no longer permanent.** A new `VideoFits` event (and `SessionAction.VideoFits`) clears only `TOO_SMALL` once the player fits again, and the lesson again needs 80 % watched. The panel measures the progress line and button first (`SubcomposeLayout`) instead of reserving a fixed 128 dp.
  - **`LeaveScreen` also clears `lastPlayingMs`,** so the first sample after coming back starts a new step.
  - **The image URL policy also refuses** `.internal`, `.lan`, `.home.arpa` and `.localhost` names (and the bare names), as well as `.ts.net`, `.local` and `localhost`.
  - **`ImageFetcher` has a 10 s socket timeout.** The image load is kept by `LessonView` (`rememberLessonImage`), outside the lazy list.
  - **`check_player_lockdown.py` is stricter:**
    - it flags `android.webkit.` anywhere outside the player file;
    - it also forbids `androidx.webkit`, web messaging, file-URL access, `MIXED_CONTENT_ALWAYS_ALLOW`, and file/content access or third-party cookies switched on;
    - it requires `javaScriptCanOpenWindowsAutomatically = false`, `onPermissionRequest` and `onPageStarted`, counting only code (not comments or strings).
  - **`check_no_remote_media.py` also bans `imageLoader` and `ImageLoad`** in Markdown code.
  - **Lesson types come from `LessonType`** in `domain/session/`.

**Approved:** auto (spec-reviewer Ready), 2026-12-01
