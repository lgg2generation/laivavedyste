package lt.ekdev.learnunlock.ui.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import lt.ekdev.learnunlock.domain.media.UnavailableReason
import lt.ekdev.learnunlock.domain.media.VideoWatch
import lt.ekdev.learnunlock.domain.media.playerHeightPx
import lt.ekdev.learnunlock.domain.media.playerWidthPx
import lt.ekdev.learnunlock.domain.media.unavailableText
import lt.ekdev.learnunlock.domain.media.videoProgressLine
import lt.ekdev.learnunlock.session.SessionAction
import lt.ekdev.learnunlock.text.Strings

private enum class Slot { BELOW, FALLBACK, PLAYER }

/**
 * A video lesson's fixed top panel (FR-16): the player at the largest 16:9 size that leaves
 * room for the progress line and the button **below** it (nothing is drawn over the
 * player), then "Watched ... %" and the button. The part below is measured first, so a large
 * font scale shrinks the player instead of clipping the button. A new lesson's button
 * ([doneLabel]) is enabled once the clip is watched; a detour's is always enabled. A video
 * that cannot play shows the reason and, for a new lesson, only "Continue without
 * watching". When the player does not fit (under 200 px) the panel reports
 * [UnavailableReason.TOO_SMALL], and [SessionAction.VideoFits] once it fits again.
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
    val fallbackLabel = if (isNewLesson) Strings.videoContinueWithout else doneLabel
    if (clip == null || (unavailable != null && unavailable != UnavailableReason.TOO_SMALL)) {
        Unavailable(unavailable ?: UnavailableReason.BAD_URL, fallbackLabel, onDone)
        return
    }
    val tooSmall = unavailable == UnavailableReason.TOO_SMALL
    SubcomposeLayout(modifier = Modifier.fillMaxWidth()) { constraints ->
        val width = constraints.maxWidth
        val spacing = 8.dp.roundToPx()
        val loose = Constraints(maxWidth = width)
        // Always measured, so the player's room is the same whether it is shown or not.
        val below = subcompose(Slot.BELOW) { BelowPlayer(watch, isNewLesson, doneLabel, onDone) }.map { it.measure(loose) }
        val belowHeight = below.sumOf { it.height }
        val maxHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else Int.MAX_VALUE / 2
        val heightPx = playerHeightPx(width, maxHeight - belowHeight - spacing)
        val player = subcompose(Slot.PLAYER) {
            when {
                heightPx == null -> if (!tooSmall) {
                    LaunchedEffect(clip) { send(SessionAction.VideoUnavailable(UnavailableReason.TOO_SMALL)) }
                }
                tooSmall -> LaunchedEffect(clip) { send(SessionAction.VideoFits) }
                else -> YouTubeClipPlayer(
                    clip = clip,
                    onSample = { raw -> send(SessionAction.VideoSample(raw)) },
                    onUnavailable = { reason -> send(SessionAction.VideoUnavailable(reason)) },
                    onBackground = { send(SessionAction.LeaveScreen) },
                )
            }
        }.map {
            val h = heightPx ?: 0
            it.measure(Constraints.fixed(minOf(playerWidthPx(h), width), h))
        }
        if (tooSmall || heightPx == null) {
            val fallback = subcompose(Slot.FALLBACK) { Unavailable(UnavailableReason.TOO_SMALL, fallbackLabel, onDone) }
                .map { it.measure(loose) }
            layout(width, fallback.sumOf { it.height }) {
                player.forEach { it.place(0, 0) }
                var y = 0
                fallback.forEach { it.place(0, y); y += it.height }
            }
        } else {
            layout(width, heightPx + spacing + belowHeight) {
                player.forEach { it.place((width - it.width) / 2, 0) }
                var y = heightPx + spacing
                below.forEach { it.place(0, y); y += it.height }
            }
        }
    }
}

@Composable
private fun BelowPlayer(watch: VideoWatch, isNewLesson: Boolean, doneLabel: String, onDone: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

@Composable
private fun Unavailable(reason: UnavailableReason, buttonLabel: String, onDone: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = Strings.videoUnavailable, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        Text(text = unavailableText(reason), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(text = buttonLabel)
        }
    }
}
