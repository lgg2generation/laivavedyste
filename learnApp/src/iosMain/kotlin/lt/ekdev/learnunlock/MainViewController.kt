package lt.ekdev.learnunlock

import androidx.compose.ui.window.ComposeUIViewController
import io.ktor.client.engine.darwin.Darwin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import lt.ekdev.learnunlock.data.local.DriverFactory
import lt.ekdev.learnunlock.data.settings.PlatformCredentialStore

private val deps: AppDependencies by lazy {
    AppDependencies.create(
        driver = DriverFactory().create(),
        credentials = PlatformCredentialStore(),
        httpEngine = Darwin.create(),
        dbDispatcher = Dispatchers.Default,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    )
}

@Suppress("unused") // called from Swift once an iOS app exists
fun MainViewController() = ComposeUIViewController { App(deps) }
