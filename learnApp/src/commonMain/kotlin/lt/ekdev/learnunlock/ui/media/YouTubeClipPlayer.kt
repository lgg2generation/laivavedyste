package lt.ekdev.learnunlock.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import lt.ekdev.learnunlock.domain.media.UnavailableReason
import lt.ekdev.learnunlock.domain.media.YouTubeClip

/**
 * The in-app YouTube player of a video lesson (FR-16, `add-rich-media` design §2), sized by
 * [modifier] (16:9 from `playerHeightPx`; nothing is drawn over it). About once per second
 * while the app is in the foreground it hands the raw `window.luSample()` result to
 * [onSample]; it pauses when the app leaves the foreground and when the player moves to
 * another video, calling [onBackground] for the former (watched parts are then stored);
 * [onUnavailable] reports a page that cannot load, the 30 s timeout or a
 * crashed renderer. Common code never names the platform's browser view.
 */
@Composable
expect fun YouTubeClipPlayer(
    clip: YouTubeClip,
    onSample: (String?) -> Unit,
    onUnavailable: (UnavailableReason) -> Unit,
    onBackground: () -> Unit,
    modifier: Modifier = Modifier,
)
