package lt.ekdev.learnunlock

import android.content.Context
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import lt.ekdev.learnunlock.blocker.AndroidBootClock
import lt.ekdev.learnunlock.blocker.AndroidFocusGate
import lt.ekdev.learnunlock.data.local.DriverFactory
import lt.ekdev.learnunlock.data.settings.PlatformCredentialStore
import lt.ekdev.learnunlock.speech.AndroidSpeechInput

/**
 * One set of dependencies per process, shared by [MainActivity], the blocker service and
 * the block screen, so an Activity re-creation never starts a second sync engine and the
 * service sees the same gate as the UI.
 */
internal object AppGraph {
    private var deps: AppDependencies? = null
    private var speech: AndroidSpeechInput? = null

    /** Explain-back speech (FR-15): one per process; [MainActivity] attaches its permission launcher. */
    @Synchronized
    fun speech(context: Context): AndroidSpeechInput =
        speech ?: AndroidSpeechInput(context.applicationContext).also { speech = it }

    /**
     * The app's scope. The engine catches its own failures; the handler keeps anything left
     * from crashing the app. It logs nothing: an exception's text may hold the backend URL.
     */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, _ -> })

    @Synchronized
    fun get(context: Context): AppDependencies {
        val app = context.applicationContext
        return deps ?: AppDependencies.create(
            driver = DriverFactory(app).create(),
            credentials = PlatformCredentialStore(app),
            httpEngine = OkHttp.create(),
            imageEngine = OkHttp.create(),
            dbDispatcher = Dispatchers.IO,
            scope = scope,
            focusGate = AndroidFocusGate(app),
            bootClock = AndroidBootClock(app),
            speech = speech(app),
        ).also { deps = it }
    }
}
