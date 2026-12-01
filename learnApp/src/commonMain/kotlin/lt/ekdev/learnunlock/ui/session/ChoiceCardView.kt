package lt.ekdev.learnunlock.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import lt.ekdev.learnunlock.domain.session.CardKind
import lt.ekdev.learnunlock.domain.session.CardStep
import lt.ekdev.learnunlock.domain.session.SessionState
import lt.ekdev.learnunlock.session.SessionAction
import lt.ekdev.learnunlock.text.Strings

/** A multiple-choice card: options in display order, then right/wrong, the answer and Continue (FR-18). */
@Composable
fun ChoiceCardView(state: SessionState.Card, send: (SessionAction) -> Unit) {
    val options = (state.card.kind as? CardKind.Choice)?.options.orEmpty()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = state.card.prompt, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        when (val step = state.step) {
            CardStep.Choosing -> {
                for (option in options) {
                    OutlinedButton(
                        onClick = { send(SessionAction.Pick(option)) },
                        enabled = !state.busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(text = option)
                    }
                }
                ErrorLine(state.error)
            }
            is CardStep.Graded -> {
                Text(
                    text = if (step.correct) Strings.sessionCorrect else Strings.sessionIncorrect,
                    style = MaterialTheme.typography.titleLarge,
                    color = if (step.correct) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
                Labelled(Strings.sessionYourAnswer, step.picked)
                Labelled(Strings.sessionAnswer, state.card.answer.orEmpty())
                state.card.explanation?.takeIf { it.isNotBlank() }?.let { Labelled(Strings.sessionWhy, it) }
                OutlinedButton(
                    onClick = { send(SessionAction.ShowLesson) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(text = Strings.sessionShowLesson)
                }
                Button(
                    onClick = { send(SessionAction.Continue) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(text = Strings.sessionContinueButton)
                }
            }
            is CardStep.Prompt, is CardStep.Revealed -> Unit // recall steps are drawn by RecallCardView
            is CardStep.Answering, is CardStep.Grading, is CardStep.ExplainResult -> Unit // explain steps: ExplainCardView
        }
    }
}
