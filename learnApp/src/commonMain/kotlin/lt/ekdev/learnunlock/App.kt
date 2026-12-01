package lt.ekdev.learnunlock

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.domain.greetingFor
import lt.ekdev.learnunlock.ui.HomeScreen
import lt.ekdev.learnunlock.ui.theme.LearnTheme

/** Shared entry point for Android and iOS. */
@Composable
fun App() {
    // Hour in the device time zone, read once and not refreshed while the app stays open;
    // fine for this placeholder until the session screen (add-session-screen) replaces it.
    val hour = remember { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).hour }
    LearnTheme {
        HomeScreen(greeting = greetingFor(hour))
    }
}
