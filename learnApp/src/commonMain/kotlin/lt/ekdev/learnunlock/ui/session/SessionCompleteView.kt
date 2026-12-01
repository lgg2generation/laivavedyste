package lt.ekdev.learnunlock.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import lt.ekdev.learnunlock.session.SessionHeader
import lt.ekdev.learnunlock.text.Strings

/** A button on the complete view: a redo or practice round (`add-daily-gate-blocker` design §10). */
data class CompleteAction(val label: String, val onClick: () -> Unit)

/**
 * "Session complete" (or [nothingText]), the counts, [action] when the blocker offers one,
 * and Home (FR-18).
 */
@Composable
fun SessionCompleteView(
    nothingToLearn: Boolean,
    header: SessionHeader?,
    onHome: () -> Unit,
    action: CompleteAction? = null,
    nothingText: String = Strings.sessionNothingToLearn,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = if (nothingToLearn) nothingText else Strings.sessionComplete,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (header != null && header.total > 0) {
            Text(
                text = Strings.sessionCardsDone + " " + header.settled + " / " + header.total,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        if (action != null) {
            Button(
                onClick = action.onClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(text = action.label)
            }
        }
        OutlinedButton(
            onClick = onHome,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(text = Strings.sessionHome)
        }
    }
}
