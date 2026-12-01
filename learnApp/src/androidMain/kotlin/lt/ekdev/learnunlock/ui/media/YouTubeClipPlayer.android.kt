package lt.ekdev.learnunlock.ui.media

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.delay
import lt.ekdev.learnunlock.domain.media.NavDecision
import lt.ekdev.learnunlock.domain.media.PLAYER_BASE_URL
import lt.ekdev.learnunlock.domain.media.UnavailableReason
import lt.ekdev.learnunlock.domain.media.YouTubeClip
import lt.ekdev.learnunlock.domain.media.parsePlayerSample
import lt.ekdev.learnunlock.domain.media.playerNavigation
import lt.ekdev.learnunlock.domain.media.playerTimedOut
import lt.ekdev.learnunlock.domain.media.sampleFits
import lt.ekdev.learnunlock.domain.media.youTubePlayerHtml

private const val POLL_MS = 1_000L
private const val API_SCRIPT = "https://www.youtube.com/iframe_api"

/**
 * The only file that touches `android.webkit` (`scripts/check_player_lockdown.py`). A
 * locked-down system WebView per lesson showing the local page of `youTubePlayerHtml`,
 * loaded with the app ID as base URL (Referer, YouTube RMF). Kotlin polls the page with
 * `evaluateJavascript` (main frame only); the page gets no bridge object. Every decision
 * is in `domain/media` (FR-16, `add-rich-media` design §2).
 */
@Composable
actual fun YouTubeClipPlayer(
    clip: YouTubeClip,
    onSample: (String?) -> Unit,
    onUnavailable: (UnavailableReason) -> Unit,
    onBackground: () -> Unit,
    modifier: Modifier,
) {
    // A new clip gets a new view and a new AndroidView node: back-to-back video lessons
    // never show the previous lesson's destroyed view.
    key(clip) { ClipPlayer(clip, onSample, onUnavailable, onBackground, modifier) }
}

@Composable
private fun ClipPlayer(
    clip: YouTubeClip,
    onSample: (String?) -> Unit,
    onUnavailable: (UnavailableReason) -> Unit,
    onBackground: () -> Unit,
    modifier: Modifier,
) {
    val html = remember(clip) { youTubePlayerHtml(clip) }
    if (html == null) {
        LaunchedEffect(clip) { onUnavailable(UnavailableReason.BAD_CLIP) }
        return
    }
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val host = remember(clip) { PlayerHost() }
    SideEffect {
        host.onSample = onSample
        host.onUnavailable = onUnavailable
        host.onBackground = onBackground
        host.openExternally = { url ->
            // No browser or a refused intent: nothing happens; no exception text is shown.
            try {
                uriHandler.openUri(url)
            } catch (e: Exception) {
                Unit
            }
        }
    }
    val view = remember(clip) { createPlayerView(context, html, host) }
    val lifecycle = remember(context) { context.findLifecycleOwner()?.lifecycle }

    DisposableEffect(view) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                // No background playback: pause and stop polling (the poll loop checks STARTED).
                Lifecycle.Event.ON_STOP -> {
                    host.pause(view)
                    host.onBackground()
                }
                // The 30 s wait for a ready player counts only while the app is visible.
                Lifecycle.Event.ON_START -> if (!host.readySeen) host.loadedAtMs = SystemClock.elapsedRealtime()
                else -> Unit
            }
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            host.destroy(view)
        }
    }

    LaunchedEffect(view) {
        while (!host.gone) {
            delay(POLL_MS)
            val started = lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) ?: true
            if (!started || host.gone) continue
            if (playerTimedOut(host.loadedAtMs, SystemClock.elapsedRealtime(), host.readySeen)) {
                host.fail(UnavailableReason.TIMEOUT)
                break
            }
            view.evaluateJavascript("window.luSample()") { raw -> host.onRaw(view, clip, raw) }
        }
    }

    AndroidView(factory = { view }, modifier = modifier)
}

/** State shared by the view's clients, the lifecycle observer and the poll loop (main thread only). */
private class PlayerHost {
    var onSample: (String?) -> Unit = {}
    var onUnavailable: (UnavailableReason) -> Unit = {}
    var onBackground: () -> Unit = {}
    var openExternally: (String) -> Unit = {}
    var loadedAtMs: Long = SystemClock.elapsedRealtime()
    var readySeen = false
    var pageStarted = false
    var gone = false
        private set

    fun onRaw(view: WebView, clip: YouTubeClip, raw: String?) {
        if (gone) return
        val sample = parsePlayerSample(raw) ?: return
        if (sample.state >= -1) readySeen = true
        if (!sampleFits(sample, clip)) {
            // An end-screen suggestion started another video: pause it; the sample is dropped.
            pause(view)
            return
        }
        onSample(raw)
    }

    fun pause(view: WebView) {
        if (!gone) view.evaluateJavascript("window.luPause()", null)
    }

    fun fail(reason: UnavailableReason) {
        if (gone) return
        gone = true
        onUnavailable(reason)
    }

    private var crashed = false
    private var destroyed = false

    /** The renderer is gone: the view must not be used again, only destroyed. */
    fun crash() {
        crashed = true
        fail(UnavailableReason.PLAYER_ERROR)
    }

    fun destroy(view: WebView) {
        if (destroyed) return
        destroyed = true
        gone = true
        if (!crashed) view.stopLoading()
        view.destroy()
    }
}

@SuppressLint("SetJavaScriptEnabled") // the IFrame Player API needs JavaScript; the page is our fixed template
private fun createPlayerView(context: Context, html: String, host: PlayerHost): WebView {
    val view = WebView(context)
    view.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        setGeolocationEnabled(false)
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        mediaPlaybackRequiresUserGesture = true
        setSupportMultipleWindows(false)
        javaScriptCanOpenWindowsAutomatically = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) safeBrowsingEnabled = true
    }
    CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
    view.webChromeClient = object : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            request.deny()
        }
    }
    view.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            // The player iframe navigates inside itself; the page never navigates.
            if (!request.isForMainFrame) return false
            val url = request.url.toString()
            if (playerNavigation(url) == NavDecision.OPEN_EXTERNALLY) host.openExternally(url)
            return true
        }

        // The page never navigates: the first main-frame page start is our loadDataWithBaseURL
        // (reported as the base URL or about:blank depending on the WebView version); any later
        // one (a form POST, a navigation that skipped shouldOverrideUrlLoading) is stopped and
        // the player given up.
        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            if (host.pageStarted) {
                view.stopLoading()
                host.fail(UnavailableReason.PLAYER_ERROR)
            } else {
                host.pageStarted = true
            }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame || request.url.toString() == API_SCRIPT) host.fail(UnavailableReason.OFFLINE)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // The app survives a crashed or killed renderer: drop this view and fall back.
            host.crash()
            return true
        }
    }
    host.loadedAtMs = SystemClock.elapsedRealtime()
    view.loadDataWithBaseURL(PLAYER_BASE_URL, html, "text/html", "utf-8", null)
    return view
}

private fun Context.findLifecycleOwner(): LifecycleOwner? {
    var c: Context? = this
    while (c != null) {
        if (c is LifecycleOwner) return c
        c = (c as? ContextWrapper)?.baseContext
    }
    return null
}
