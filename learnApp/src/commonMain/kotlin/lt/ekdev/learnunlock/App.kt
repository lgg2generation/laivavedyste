package lt.ekdev.learnunlock

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.domain.blocker.GateAction
import lt.ekdev.learnunlock.domain.blocker.GateState
import lt.ekdev.learnunlock.domain.blocker.GateStatus
import lt.ekdev.learnunlock.domain.blocker.redoButtonLabel
import lt.ekdev.learnunlock.domain.greetingFor
import lt.ekdev.learnunlock.domain.inbox.inboxButtonLabel
import lt.ekdev.learnunlock.domain.session.sessionButtonLabel
import lt.ekdev.learnunlock.domain.session.sessionSummaryLines
import lt.ekdev.learnunlock.domain.share.shareStatusLines
import lt.ekdev.learnunlock.domain.sync.syncStatusLines
import lt.ekdev.learnunlock.text.Strings
import lt.ekdev.learnunlock.ui.HomeScreen
import lt.ekdev.learnunlock.ui.SettingsScreen
import lt.ekdev.learnunlock.ui.blocker.BlockerCard
import lt.ekdev.learnunlock.ui.inbox.InboxHomeCard
import lt.ekdev.learnunlock.ui.inbox.InboxScreen
import lt.ekdev.learnunlock.ui.session.CompleteAction
import lt.ekdev.learnunlock.ui.session.SessionScreen
import lt.ekdev.learnunlock.ui.theme.LearnTheme

/** Where the app opens: home, or (from Android's block screen) the session, a redo or a practice round. */
enum class StartScreen { HOME, SESSION, REDO, PRACTICE }

private enum class Screen { HOME, SETTINGS, SESSION, PRACTICE, REDO, INBOX }

private fun StartScreen.toScreen(): Screen = when (this) {
    StartScreen.HOME -> Screen.HOME
    StartScreen.SESSION -> Screen.SESSION
    StartScreen.REDO -> Screen.REDO
    StartScreen.PRACTICE -> Screen.PRACTICE
}

private fun GateAction.toScreen(): Screen = when (this) {
    GateAction.SESSION -> Screen.SESSION
    GateAction.REDO -> Screen.REDO
    GateAction.PRACTICE -> Screen.PRACTICE
}

/**
 * Shared entry point for Android and iOS. The start-of-app sync runs once per process in
 * [AppDependencies.create] (FR-19). A [start] other than home switches to that screen once
 * per [startKey] (a new key per request, so the same request twice is applied twice, and a
 * restored screen is not overridden by an old request).
 */
@Composable
fun App(deps: AppDependencies, start: StartScreen = StartScreen.HOME, startKey: Int = 0) {
    // Hour in the device time zone for the greeting, read once and not refreshed while the app stays open.
    val zone = remember { TimeZone.currentSystemDefault() }
    val hour = remember { Clock.System.now().toLocalDateTime(zone).hour }
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    val status by deps.engine.status.collectAsState()
    val shareCounts by deps.shares.counts.collectAsState()
    val summary by deps.session.summary.collectAsState()
    val gate by deps.gate.status.collectAsState()
    val inboxCount by deps.inbox.count.collectAsState()
    var now by remember { mutableStateOf(Clock.System.now()) }
    var blockerOn by remember { mutableStateOf(deps.focusGate.isEnabled()) }

    var consumedKey by rememberSaveable { mutableStateOf(-1) }
    LaunchedEffect(start, startKey) {
        if (start != StartScreen.HOME && startKey != consumedKey) screen = start.toScreen()
        consumedKey = startKey
    }

    // The home card follows the store: refreshed when home is shown and after each sync.
    LaunchedEffect(screen, status.running) {
        if (screen == Screen.HOME && !status.running) {
            deps.session.refreshSummary()
            deps.gate.refresh()
            deps.inbox.refreshCount()
            deps.shares.refreshCounts()
        }
    }

    // Like Laivavedys's FocusCard: notice the service being switched on and the time running down.
    if (deps.focusGate.supported && screen == Screen.HOME) {
        LaunchedEffect(Unit) {
            while (true) {
                now = Clock.System.now()
                blockerOn = deps.focusGate.isEnabled()
                deps.gate.statusAt(now)
                delay(1_000)
            }
        }
    }

    // After the daily session or a round: a redo round while cards lack a real answer, else
    // practice once the gate is passed. During an emergency the fields of the state under it
    // still tell which (redoCount > 0, or unlocked time > 0 for a passed gate).
    fun nextRound(g: GateStatus): CompleteAction? = when {
        !deps.focusGate.supported -> null
        g.redoCount > 0 -> CompleteAction(redoButtonLabel(g.redoCount)) {
            if (screen == Screen.REDO) deps.redo.open() else screen = Screen.REDO
        }
        g.state == GateState.LOCKED_SESSION || g.state == GateState.LOCKED_NO_CONTENT -> null
        g.state == GateState.EMERGENCY && g.unlockedMs == 0L -> null
        else -> CompleteAction(Strings.gateEarnMoreTime) {
            if (screen == Screen.PRACTICE) deps.practice.open() else screen = Screen.PRACTICE
        }
    }

    val blockerCard: @Composable () -> Unit = {
        BlockerCard(
            enabled = blockerOn,
            status = gate,
            now = now,
            zone = zone,
            onAppInfo = { deps.focusGate.openAppInfo() },
            onTurnOn = { deps.focusGate.openServiceSettings() },
            onAction = { screen = it.toScreen() },
        )
    }

    LearnTheme {
        when (screen) {
            Screen.HOME -> HomeScreen(
                greeting = greetingFor(hour),
                sessionLines = sessionSummaryLines(summary),
                sessionButton = sessionButtonLabel(summary),
                onSession = { screen = Screen.SESSION },
                syncLines = syncStatusLines(status, zone) + shareStatusLines(shareCounts.pending, shareCounts.rejected),
                syncing = status.running,
                onSyncNow = { deps.engine.requestSync(pull = true) },
                onSettings = { screen = Screen.SETTINGS },
                blockerCard = if (deps.focusGate.supported) blockerCard else null,
                inboxCard = { InboxHomeCard(label = inboxButtonLabel(inboxCount), onOpen = { screen = Screen.INBOX }) },
            )
            Screen.SETTINGS -> SettingsScreen(
                engine = deps.engine,
                onDone = { screen = Screen.HOME },
            )
            Screen.SESSION -> SessionScreen(
                controller = deps.session,
                onHome = { screen = Screen.HOME },
                imageLoader = deps.imageLoader,
                speech = deps.speech,
                completeAction = nextRound(gate),
            )
            Screen.PRACTICE -> SessionScreen(
                controller = deps.practice,
                onHome = { screen = Screen.HOME },
                imageLoader = deps.imageLoader,
                speech = deps.speech,
                title = Strings.practiceTitle,
                completeAction = nextRound(gate),
                nothingText = Strings.practiceNothingLeft,
            )
            Screen.REDO -> SessionScreen(
                controller = deps.redo,
                onHome = { screen = Screen.HOME },
                imageLoader = deps.imageLoader,
                speech = deps.speech,
                title = Strings.redoTitle,
                completeAction = nextRound(gate),
                nothingText = Strings.redoNothingLeft,
            )
            Screen.INBOX -> InboxScreen(
                controller = deps.inbox,
                onHome = { screen = Screen.HOME },
                onSettings = { screen = Screen.SETTINGS },
            )
        }
    }
}
