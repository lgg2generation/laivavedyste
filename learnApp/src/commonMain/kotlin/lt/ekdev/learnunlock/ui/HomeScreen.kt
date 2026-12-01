package lt.ekdev.learnunlock.ui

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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import lt.ekdev.learnunlock.text.Strings

/**
 * Home screen: app title, time-of-day [greeting], today's session card ([sessionLines] and
 * a Start / Continue / Review button, FR-18), the [blockerCard] where blocking is supported
 * (FR-05), the [inboxCard] (FR-22) and the sync status card (FR-19).
 */
@Composable
fun HomeScreen(
    greeting: String,
    sessionLines: List<String>,
    sessionButton: String,
    onSession: () -> Unit,
    syncLines: List<String>,
    syncing: Boolean,
    onSyncNow: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    blockerCard: (@Composable () -> Unit)? = null,
    inboxCard: (@Composable () -> Unit)? = null,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = Strings.appTitle,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = greeting,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = Strings.todaySessionTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    for (line in sessionLines) {
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Button(
                        onClick = onSession,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(text = sessionButton)
                    }
                }
            }
            blockerCard?.invoke()
            inboxCard?.invoke()
            SyncStatusCard(
                lines = syncLines,
                syncing = syncing,
                onSyncNow = onSyncNow,
                onSettings = onSettings,
            )
        }
    }
}
