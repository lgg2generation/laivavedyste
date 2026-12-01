package lt.ekdev.learnunlock

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.domain.greetingFor
import lt.ekdev.learnunlock.domain.sync.syncStatusLines
import lt.ekdev.learnunlock.ui.HomeScreen
import lt.ekdev.learnunlock.ui.SettingsScreen
import lt.ekdev.learnunlock.ui.theme.LearnTheme

private enum class Screen { HOME, SETTINGS }

/** Shared entry point for Android and iOS. Syncs once on start (FR-19). */
@Composable
fun App(deps: AppDependencies) {
    // Hour in the device time zone, read once and not refreshed while the app stays open;
    // fine for this placeholder until the session screen (add-session-screen) replaces it.
    val zone = remember { TimeZone.currentSystemDefault() }
    val hour = remember { Clock.System.now().toLocalDateTime(zone).hour }
    var screen by remember { mutableStateOf(Screen.HOME) }
    val status by deps.engine.status.collectAsState()

    LaunchedEffect(Unit) {
        deps.engine.refreshStatus()
        deps.engine.requestSync(pull = true)
    }

    LearnTheme {
        when (screen) {
            Screen.HOME -> HomeScreen(
                greeting = greetingFor(hour),
                syncLines = syncStatusLines(status, zone),
                syncing = status.running,
                onSyncNow = { deps.engine.requestSync(pull = true) },
                onSettings = { screen = Screen.SETTINGS },
            )
            Screen.SETTINGS -> SettingsScreen(
                engine = deps.engine,
                credentials = deps.credentials,
                onDone = { screen = Screen.HOME },
            )
        }
    }
}
