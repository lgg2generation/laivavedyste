package lt.ekdev.learnunlock.ui.blocker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.domain.blocker.GateAction
import lt.ekdev.learnunlock.domain.blocker.GateRules
import lt.ekdev.learnunlock.domain.blocker.GateState
import lt.ekdev.learnunlock.domain.blocker.GateStatus
import lt.ekdev.learnunlock.domain.blocker.TOP_UP_CARDS
import lt.ekdev.learnunlock.domain.blocker.gateAction
import lt.ekdev.learnunlock.domain.blocker.gateActionLabel
import lt.ekdev.learnunlock.domain.blocker.gateStatusLines
import lt.ekdev.learnunlock.text.Strings

/**
 * Shown instead of a locked app (FR-05, FR-06, FR-08; Android's `BlockActivity`): what is
 * locked, today's progress, the button into the session, a redo round or a practice round,
 * the emergency unlock and Close.
 */
@Composable
fun BlockScreen(
    label: String,
    status: GateStatus,
    now: Instant,
    zone: TimeZone,
    onAction: (GateAction) -> Unit,
    onEmergency: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier = modifier.fillMaxSize(), color = colors.background) {
        Column(
            modifier = Modifier
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = label + " " + Strings.gateIsLocked,
                style = MaterialTheme.typography.headlineSmall,
                color = colors.onBackground,
                textAlign = TextAlign.Center,
            )
            for (line in gateStatusLines(status, now, zone)) {
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            val progress = when (status.state) {
                GateState.LOCKED_SESSION -> if (status.total > 0) status.settled.toFloat() / status.total else null
                GateState.OUT_OF_TIME -> status.halvesTowardNext.toFloat() / (TOP_UP_CARDS * 2)
                else -> null
            }
            if (progress != null) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            gateAction(status)?.let { action ->
                Button(
                    onClick = { onAction(action) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(text = gateActionLabel(action, status))
                }
            }
            if (GateRules.canStartEmergency(status)) {
                OutlinedButton(onClick = onEmergency, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(text = Strings.gateEmergencyButton)
                }
            }
            TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(text = Strings.gateClose)
            }
        }
    }
}
