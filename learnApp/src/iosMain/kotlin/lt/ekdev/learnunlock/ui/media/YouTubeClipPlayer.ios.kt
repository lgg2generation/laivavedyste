package lt.ekdev.learnunlock.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import lt.ekdev.learnunlock.domain.media.UnavailableReason
import lt.ekdev.learnunlock.domain.media.YouTubeClip

/** No player on iOS yet (iOS later): the lesson shows the unavailable fallback at once. */
@Composable
actual fun YouTubeClipPlayer(
    clip: YouTubeClip,
    onSample: (String?) -> Unit,
    onUnavailable: (UnavailableReason) -> Unit,
    onBackground: () -> Unit,
    modifier: Modifier,
) {
    LaunchedEffect(clip) { onUnavailable(UnavailableReason.NOT_SUPPORTED) }
}
