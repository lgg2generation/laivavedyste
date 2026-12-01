package lt.ekdev.learnunlock

import androidx.compose.ui.window.ComposeUIViewController
import io.ktor.client.engine.darwin.Darwin
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import lt.ekdev.learnunlock.blocker.IosFocusGate
import lt.ekdev.learnunlock.blocker.ProcessBootClock
import lt.ekdev.learnunlock.data.local.DriverFactory
import lt.ekdev.learnunlock.data.settings.PlatformCredentialStore
import lt.ekdev.learnunlock.speech.IosSpeechInput

private val deps: AppDependencies by lazy {
    AppDependencies.create(
        driver = DriverFactory().create(),
        credentials = PlatformCredentialStore(),
        httpEngine = Darwin.create(),
        imageEngine = Darwin.create(),
        dbDispatcher = Dispatchers.Default,
        // The engine catches its own failures; this keeps anything left from crashing the app.
        // It logs nothing: an exception's text may hold the backend URL.
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, _ -> }),
        focusGate = IosFocusGate,
        bootClock = ProcessBootClock(),
        speech = IosSpeechInput,
    )
}

@Suppress("unused") // called from Swift once an iOS app exists
fun MainViewController() = ComposeUIViewController { App(deps) }
