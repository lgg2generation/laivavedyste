package lt.ekdev.learnunlock

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {

    // The block screen opens the session, a redo or a practice round (extra `open`).
    private var start by mutableStateOf(StartScreen.HOME)
    private var startKey by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val deps = AppGraph.get(applicationContext)
        if (savedInstanceState == null) readStart(intent)
        setContent {
            App(deps, start, startKey)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readStart(intent)
    }

    private fun readStart(intent: Intent?) {
        val open = when (intent?.getStringExtra(EXTRA_OPEN)) {
            OPEN_SESSION -> StartScreen.SESSION
            OPEN_REDO -> StartScreen.REDO
            OPEN_PRACTICE -> StartScreen.PRACTICE
            else -> return
        }
        start = open
        startKey++
    }

    companion object {
        const val EXTRA_OPEN = "open"
        const val OPEN_SESSION = "session"
        const val OPEN_REDO = "redo"
        const val OPEN_PRACTICE = "practice"
    }
}
