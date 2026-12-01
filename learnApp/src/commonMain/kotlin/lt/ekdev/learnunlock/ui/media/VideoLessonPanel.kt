package lt.ekdev.learnunlock.ui.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import lt.ekdev.learnunlock.domain.media.UnavailableReason
import lt.ekdev.learnunlock.domain.media.VideoWatch
import lt.ekdev.learnunlock.domain.media.playerHeightPx
import lt.ekdev.learnunlock.domain.media.playerWidthPx
import lt.ekdev.learnunlock.domain.media.unavailableText
import lt.ekdev.learnunlock.domain.media.videoProgressLine
import lt.ekdev.learnunlock.session.SessionAction
import lt.ekdev.learnunlock.text.Strings

/** Height kept below the player for the progress line and the button (design §2). */
private val BELOW_PLAYER = 128.dp

/**
 * A video lesson's fixed top panel (FR-16): the player at the largest 16:9 size that leaves
 * room for the progress line and the button **below** it (nothing is drawn over the
 * player), then "Watched ... %" and the button. A new lesson's button ([doneLabel]) is
 * enabled once the clip is watched; a detour's is always enabled. A video that cannot play
 * shows the reason and, for a new lesson, only "Continue without watching".
 */
@Composable
fun VideoLessonPanel(
    watch: VideoWatch,
    isNewLesson: Boolean,
    doneLabel: String,
    onDone: () -> Unit,
    send: (SessionAction) -> Unit,
) {
    val clip = watch.clip
    val unavailable = watch.unavailable
    if (clip == null || unavailable != null) {
        Unavailable(unavailable ?: UnavailableReason.BAD_URL, if (isNewLesson) Strings.videoContinueWithout else doneLabel, onDone)
        return
    }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val widthPx = constraints.maxWidth
        val maxHeightPx = with(density) { (maxHeight - BELOW_PLAYER).roundToPx() }
        val heightPx = playerHeightPx(widthPx, maxHeightPx)
        if (heightPx == null) {
            LaunchedEffect(clip) { send(SessionAction.VideoUnavailable(UnavailableReason.TOO_SMALL)) }
        } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val w = with(density) { minOf(playerWidthPx(heightPx), widthPx).toDp() }
                val h = with(density) { heightPx.toDp() }
                YouTubeClipPlayer(
                    clip = clip,
                    onSample = { raw -> send(SessionAction.VideoSample(raw)) },
                    onUnavailable = { reason -> send(SessionAction.VideoUnavailable(reason)) },
                    onBackground = { send(SessionAction.LeaveScreen) },
                    modifier = Modifier.size(w, h),
                )
            }
            Text(
                text = if (watch.isDone) Strings.videoWatchedDone else videoProgressLine(watch.watchedPercent),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Button(
                onClick = onDone,
                enabled = !isNewLesson || watch.isDone,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(text = doneLabel)
            }
        }
    }
}

@Composable
private fun Unavailable(reason: UnavailableReason, buttonLabel: String, onDone: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = Strings.videoUnavailable, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        Text(text = unavailableText(reason), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(text = buttonLabel)
        }
    }
}
