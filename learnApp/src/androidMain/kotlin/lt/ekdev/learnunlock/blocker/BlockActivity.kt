package lt.ekdev.learnunlock.blocker

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.AppGraph
import lt.ekdev.learnunlock.MainActivity
import lt.ekdev.learnunlock.domain.blocker.BlockList
import lt.ekdev.learnunlock.domain.blocker.GateAction
import lt.ekdev.learnunlock.text.Strings
import lt.ekdev.learnunlock.ui.blocker.BlockScreen
import lt.ekdev.learnunlock.ui.theme.LearnTheme

/** Shown by [BlockerService] instead of a locked app (port of Laivavedys's `BlockActivity`); content in [BlockScreen]. */
class BlockActivity : ComponentActivity() {

    private var label by mutableStateOf(Strings.gateBlockedApps)
    private var blockedPackage: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val deps = AppGraph.get(applicationContext)
        readExtras(intent)
        setContent {
            val status by deps.gate.status.collectAsState()
            var now by remember { mutableStateOf(Clock.System.now()) }
            val zone = remember { TimeZone.currentSystemDefault() }
            val scope = rememberCoroutineScope()
            LaunchedEffect(Unit) {
                while (true) {
                    now = Clock.System.now()
                    deps.gate.statusAt(now)
                    delay(1_000)
                }
            }
            LearnTheme {
                BlockScreen(
                    label = label,
                    status = status,
                    now = now,
                    zone = zone,
                    onAction = ::openApp,
                    onEmergency = {
                        scope.launch {
                            if (deps.gate.startEmergency(label)) reopenBlockedApp()
                        }
                    },
                    onClose = ::finish,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val gate = AppGraph.get(applicationContext).gate
        AppGraph.scope.launch { gate.refresh() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readExtras(intent)
    }

    private fun readExtras(intent: Intent?) {
        intent?.getStringExtra(EXTRA_LABEL)?.let { label = it }
        blockedPackage = intent?.getStringExtra(EXTRA_PACKAGE)
    }

    /** Today's session, a redo round or a practice round in the app. */
    private fun openApp(action: GateAction) {
        val open = when (action) {
            GateAction.SESSION -> MainActivity.OPEN_SESSION
            GateAction.REDO -> MainActivity.OPEN_REDO
            GateAction.PRACTICE -> MainActivity.OPEN_PRACTICE
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_OPEN, open),
        )
        finish()
    }

    /** After an emergency unlock: back to the app (or browser) that was closed; only blocked apps and the two browsers. */
    private fun reopenBlockedApp() {
        val pkg = blockedPackage?.takeIf { it in BlockList.BLOCKED_APPS || it in BlockList.BROWSERS }
        val launch = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
        if (launch != null) runCatching { startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        finish()
    }

    companion object {
        const val EXTRA_LABEL = "label"
        const val EXTRA_PACKAGE = "package"
    }
}
