package lt.ekdev.learnunlock

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import lt.ekdev.learnunlock.blocker.FocusGate
import lt.ekdev.learnunlock.data.local.DriverFactory
import lt.ekdev.learnunlock.data.settings.PlatformCredentialStore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val deps = AppGraph.get(applicationContext)
        setContent {
            App(deps)
        }
    }
}

/** One set of dependencies per process, so an Activity re-creation never starts a second sync engine. */
private object AppGraph {
    private var deps: AppDependencies? = null

    @Synchronized
    fun get(context: Context): AppDependencies = deps ?: AppDependencies.create(
        driver = DriverFactory(context).create(),
        credentials = PlatformCredentialStore(context),
        httpEngine = OkHttp.create(),
        dbDispatcher = Dispatchers.IO,
        // The engine catches its own failures; this keeps anything left from crashing the app.
        // It logs nothing: an exception's text may hold the backend URL.
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, _ -> }),
        focusGate = NoBlocker,
    ).also { deps = it }
}

/** Until the Android blocker lands (task 7): the home blocker card stays hidden. */
private object NoBlocker : FocusGate {
    override val supported: Boolean = false
    override fun isEnabled(): Boolean = false
    override fun openServiceSettings() {}
    override fun openAppInfo() {}
}
