package lt.ekdev.learnunlock.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import lt.ekdev.learnunlock.domain.session.CardKind
import lt.ekdev.learnunlock.domain.session.LessonPurpose
import lt.ekdev.learnunlock.domain.session.Phase
import lt.ekdev.learnunlock.domain.session.SessionState
import lt.ekdev.learnunlock.media.LessonImageLoader
import lt.ekdev.learnunlock.session.SessionAction
import lt.ekdev.learnunlock.session.SessionController
import lt.ekdev.learnunlock.session.SessionHeader
import lt.ekdev.learnunlock.speech.SpeechInput
import lt.ekdev.learnunlock.speech.TypeOnlySpeechInput
import lt.ekdev.learnunlock.text.Strings

/**
 * Today's session (FR-18), or a practice or redo round with [title]: a top bar with "Home"
 * and the progress header, and the body for the controller's state. Opening the screen
 * calls [SessionController.open], which keeps the current card when the session is resumed.
 * [completeAction] adds a button to the complete view; [nothingText] replaces "Nothing to
 * learn today." Leaving the screen sends [SessionAction.LeaveScreen] (a video lesson's watched
 * parts are stored, FR-16); [imageLoader] loads image lessons (FR-23); [speech] is the
 * explain cards' on-device speech input (FR-15).
 */
@Composable
fun SessionScreen(
    controller: SessionController,
    onHome: () -> Unit,
    imageLoader: LessonImageLoader,
    modifier: Modifier = Modifier,
    title: String? = null,
    completeAction: CompleteAction? = null,
    nothingText: String = Strings.sessionNothingToLearn,
    speech: SpeechInput = TypeOnlySpeechInput,
) {
    LaunchedEffect(controller) { controller.open() }
    DisposableEffect(controller) {
        onDispose { controller.send(SessionAction.LeaveScreen) }
    }
    val state by controller.state.collectAsState()
    val header by controller.header.collectAsState()
    val send: (SessionAction) -> Unit = controller::send

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onHome, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(text = Strings.sessionHome)
                }
                if (title != null) {
                    Text(text = title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
                }
            }
            header?.let { ProgressHeader(it, state) }
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                when (val s = state) {
                    SessionState.Loading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    is SessionState.Card -> when (s.card.kind) {
                        CardKind.Recall -> RecallCardView(s, send)
                        is CardKind.Choice -> ChoiceCardView(s, send)
                        CardKind.Explain -> ExplainCardView(s, send, speech)
                    }
                    // A new lesson (or the same lesson opened for another purpose) gets fresh
                    // composition state: its own player view and image load (FR-16, FR-23).
                    is SessionState.Lesson -> key(s.lesson.id, s.purpose) {
                        LessonView(
                            lesson = s.lesson,
                            media = s.media,
                            isNewLesson = s.purpose == LessonPurpose.NewLesson,
                            onDone = {
                                send(if (s.purpose == LessonPurpose.NewLesson) SessionAction.LessonRead else SessionAction.CloseLesson)
                            },
                            send = send,
                            imageLoader = imageLoader,
                        )
                    }
                    is SessionState.Complete -> SessionCompleteView(s.nothingToLearn, header, onHome, completeAction, nothingText)
                    is SessionState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(text = s.message, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
                        Button(
                            onClick = { controller.open() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text(text = Strings.sessionRetry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressHeader(header: SessionHeader, state: SessionState) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LinearProgressIndicator(
            progress = { header.settled.toFloat() / header.total.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth(),
        )
        val phase = when (header.phase) {
            Phase.REVIEWS -> Strings.sessionPhaseReviews
            Phase.LESSON -> Strings.sessionPhaseLesson
            Phase.LESSON_CARDS -> Strings.sessionPhaseLessonCards
            Phase.COMPLETE -> Strings.sessionComplete
        }
        val cardLine = if (state is SessionState.Card && header.total > 0) {
            Strings.sessionCardOf + " " + minOf(header.settled + 1, header.total) + " / " + header.total + " - " + phase
        } else {
            phase
        }
        Text(text = cardLine, style = MaterialTheme.typography.labelLarge, color = colors.onBackground)
        Text(
            text = Strings.sessionReviewsToday + " " + header.reviewsDoneToday + " / " + header.maxReviews,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
        )
    }
}
