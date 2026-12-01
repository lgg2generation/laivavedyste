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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import lt.ekdev.learnunlock.session.SessionAction
import lt.ekdev.learnunlock.text.Strings

/** A recall card: prompt and text field, then the answer and the four FSRS ratings (FR-18). */
@Composable
fun RecallCardView(state: SessionState.Card, send: (SessionAction) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = state.card.prompt, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        when (val step = state.step) {
            is CardStep.Prompt -> {
                // Local text keeps typing smooth; each change is also sent so it survives leaving the screen.
                var typed by remember(state.card.id, state.shownAt) { mutableStateOf(step.typed) }
                OutlinedTextField(
                    value = typed,
                    onValueChange = {
                        typed = it
                        send(SessionAction.Type(it))
                    },
                    placeholder = { Text(text = Strings.sessionTypeHint) },
                    minLines = 3,
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = { send(SessionAction.Reveal) },
                    enabled = !state.busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(text = Strings.sessionShowAnswer)
                }
            }
            is CardStep.Revealed -> {
                Labelled(Strings.sessionYourAnswer, step.typed.ifBlank { Strings.sessionNoAnswerTyped })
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
                    for ((rating, label) in RATINGS) {
                        FilledTonalButton(
                            onClick = { send(SessionAction.Rate(rating)) },
                            enabled = !state.busy,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                        ) {
                            Text(text = label, textAlign = TextAlign.Center, maxLines = 1)
                        }
                    }
                }
            }
            CardStep.Choosing, is CardStep.Graded -> Unit // choice steps are drawn by ChoiceCardView
            is CardStep.Answering, is CardStep.Grading, is CardStep.ExplainResult -> Unit // explain steps: ExplainCardView
        }
    }
}

private val RATINGS = listOf(
    Fsrs.AGAIN to Strings.rateAgain,
    Fsrs.HARD to Strings.rateHard,
    Fsrs.GOOD to Strings.rateGood,
    Fsrs.EASY to Strings.rateEasy,
)

/** A small label over a body text. */
@Composable
internal fun Labelled(label: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(text = body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
    }
}

@Composable
internal fun ErrorLine(error: String?) {
    if (error != null) {
        Text(text = error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}
