package lt.ekdev.learnunlock.ui.blocker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.domain.blocker.GateAction
import lt.ekdev.learnunlock.domain.blocker.GateState
import lt.ekdev.learnunlock.domain.blocker.GateStatus
import lt.ekdev.learnunlock.domain.blocker.gateActionLabel
import lt.ekdev.learnunlock.domain.blocker.gateStatusLines
import lt.ekdev.learnunlock.text.Strings

/**
 * Home card for the blocker (design §10), shown only where blocking is supported: while
 * the service is off, what it does and how to switch it on; while on, the gate's state and
 * a redo or practice button once today's session is complete.
 */
@Composable
fun BlockerCard(
    enabled: Boolean,
    status: GateStatus,
    now: Instant,
    zone: TimeZone,
    onAppInfo: () -> Unit,
    onTurnOn: () -> Unit,
    onAction: (GateAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = colors.secondaryContainer),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text = Strings.blockerTitle, style = MaterialTheme.typography.titleMedium, color = colors.onSecondaryContainer)
            if (!enabled) {
                for (line in listOf(
                    Strings.blockerIntro,
                    Strings.blockerPrivacy,
                    Strings.blockerSetupTitle,
                    Strings.blockerSetupStep1,
                    Strings.blockerSetupStep2,
                    Strings.blockerSetupLaivavedys,
                )) {
                    Text(text = line, style = MaterialTheme.typography.bodyMedium, color = colors.onSecondaryContainer)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onAppInfo, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(text = Strings.blockerAppInfo)
                    }
                    Button(onClick = onTurnOn, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(text = Strings.blockerTurnOn)
                    }
                }
            } else {
                for (line in gateStatusLines(status, now, zone)) {
                    Text(text = line, style = MaterialTheme.typography.bodyMedium, color = colors.onSecondaryContainer)
                }
                // The session button sits on the session card; here only redo and practice.
                val action = when (status.state) {
                    GateState.LOCKED_REDO -> GateAction.REDO
                    GateState.OPEN, GateState.OUT_OF_TIME -> GateAction.PRACTICE
                    else -> null
                }
                if (action != null) {
                    Button(onClick = { onAction(action) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(text = gateActionLabel(action, status))
                    }
                }
            }
        }
    }
}
