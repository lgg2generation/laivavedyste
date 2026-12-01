package lt.ekdev.learnunlock.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import lt.ekdev.learnunlock.session.SessionHeader
import lt.ekdev.learnunlock.text.Strings

/** "Session complete" (or "Nothing to learn today"), the counts, and Home (FR-18). */
@Composable
fun SessionCompleteView(nothingToLearn: Boolean, header: SessionHeader?, onHome: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = if (nothingToLearn) Strings.sessionNothingToLearn else Strings.sessionComplete,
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
        Button(
            onClick = onHome,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(text = Strings.sessionHome)
        }
    }
}
