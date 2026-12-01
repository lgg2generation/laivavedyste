package lt.ekdev.learnunlock.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import lt.ekdev.learnunlock.domain.fsrs.Fsrs
import lt.ekdev.learnunlock.domain.session.CardStep
import lt.ekdev.learnunlock.domain.session.SessionState
import lt.ekdev.learnunlock.domain.session.appendHeard
import lt.ekdev.learnunlock.domain.speech.SpeechMode
import lt.ekdev.learnunlock.grading.Grade
import lt.ekdev.learnunlock.session.SessionAction
import lt.ekdev.learnunlock.speech.SpeechInput
import lt.ekdev.learnunlock.speech.explainCheckActions
import lt.ekdev.learnunlock.text.Strings

/**
 * An explain-back card (FR-15): prompt, a text field and, with on-device recognition, a
 * microphone; then grading with "Rate myself"; then the result with the grade (if any),
 * the card's answer, Edgar's text and the four ratings, the suggested one marked. Grade
 * feedback and missing points are model output: shown only as plain text.
 */
@Composable
fun ExplainCardView(state: SessionState.Card, send: (SessionAction) -> Unit, speech: SpeechInput) {
    // Listening never outlives the card on screen.
    DisposableEffect(state.card.id, state.shownAt) {
        onDispose { speech.cancel() }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = state.card.prompt, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        when (val step = state.step) {
            is CardStep.Answering -> Answering(state, step, send, speech)
            is CardStep.Grading -> {
                Labelled(Strings.explainYourAnswer, step.text)
                Text(text = Strings.explainGrading, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                OutlinedButton(
                    onClick = { send(SessionAction.RateMyself) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(text = Strings.explainRateMyself)
                }
            }
            is CardStep.ExplainResult -> Result(state, step, send)
            is CardStep.Prompt, is CardStep.Revealed, CardStep.Choosing, is CardStep.Graded -> Unit // other card kinds
        }
    }
}

@Composable
private fun Answering(state: SessionState.Card, step: CardStep.Answering, send: (SessionAction) -> Unit, speech: SpeechInput) {
    LaunchedEffect(state.card.id, state.shownAt) { speech.refresh() }
    val mode by speech.mode.collectAsState()
    val listening by speech.listening.collectAsState()
    val partial by speech.partial.collectAsState()
    // Local text keeps typing smooth; every change and every heard phrase is also sent, so the
    // controller's text (what "Check" grades) is the same.
    var text by remember(state.card.id, state.shownAt) { mutableStateOf(step.text) }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            send(SessionAction.Type(it))
        },
        placeholder = { Text(text = Strings.explainHint) },
        minLines = 4,
        enabled = !state.busy,
        modifier = Modifier.fillMaxWidth(),
    )
    if (partial.isNotBlank()) {
        Text(text = partial, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (mode == SpeechMode.OnDevice) {
        OutlinedButton(
            onClick = {
                if (listening) {
                    speech.stop()
                } else {
                    speech.start { heard ->
                        text = appendHeard(text, heard)
                        send(SessionAction.Heard(heard))
                    }
                }
            },
            enabled = !state.busy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(text = if (listening) Strings.explainStopListening else Strings.explainSpeak)
        }
        if (listening) {
            Text(text = Strings.explainListening, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    } else {
        Text(text = Strings.explainTypeOnly, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    ErrorLine(state.error)
    Button(
        onClick = {
            // What is being said is kept: the partial on screen goes in first, then Check.
            val actions = explainCheckActions(listening, partial)
            speech.cancel()
            for (action in actions) {
                if (action is SessionAction.Heard) text = appendHeard(text, action.text)
                send(action)
            }
        },
        enabled = !state.busy,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(text = Strings.explainCheck)
    }
}

@Composable
private fun Result(state: SessionState.Card, step: CardStep.ExplainResult, send: (SessionAction) -> Unit) {
    val grade = step.grade
    if (grade != null) {
        GradeBlock(grade)
    } else if (step.asked) {
        Text(text = Strings.explainGradeUnavailable, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
    }
    Labelled(Strings.explainYourAnswer, step.text.ifBlank { Strings.sessionNoAnswerTyped })
    Labelled(Strings.sessionAnswer, state.card.answer.orEmpty())
    state.card.explanation?.takeIf { it.isNotBlank() }?.let { Labelled(Strings.sessionWhy, it) }
    OutlinedButton(
        onClick = { send(SessionAction.ShowLesson) },
        enabled = !state.busy,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(text = Strings.sessionShowLesson)
    }
    ErrorLine(state.error)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        for ((rating, label) in EXPLAIN_RATINGS) {
            val modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
            // The suggestion is marked as a filled button; any rating can be tapped.
            if (grade?.suggestedRating == rating) {
                Button(onClick = { send(SessionAction.Rate(rating)) }, enabled = !state.busy, modifier = modifier) {
                    Text(text = label, textAlign = TextAlign.Center, maxLines = 1)
                }
            } else {
                FilledTonalButton(onClick = { send(SessionAction.Rate(rating)) }, enabled = !state.busy, modifier = modifier) {
                    Text(text = label, textAlign = TextAlign.Center, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun GradeBlock(grade: Grade) {
    Text(text = scoreLine(grade), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    if (grade.feedback.isNotBlank()) Labelled(Strings.explainFeedback, grade.feedback)
    if (grade.missingPoints.isNotEmpty()) Labelled(Strings.explainMissing, grade.missingPoints.joinToString("\n") { "- $it" })
}

private fun scoreLine(grade: Grade): String =
    Strings.explainScoreLine(grade.score, EXPLAIN_RATINGS.firstOrNull { it.first == grade.suggestedRating }?.second.orEmpty())

private val EXPLAIN_RATINGS = listOf(
    Fsrs.AGAIN to Strings.rateAgain,
    Fsrs.HARD to Strings.rateHard,
    Fsrs.GOOD to Strings.rateGood,
    Fsrs.EASY to Strings.rateEasy,
)
