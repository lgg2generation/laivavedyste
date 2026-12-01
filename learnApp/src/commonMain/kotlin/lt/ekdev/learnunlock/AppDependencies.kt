package lt.ekdev.learnunlock

import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.engine.HttpClientEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.blocker.FocusGate
import lt.ekdev.learnunlock.blocker.GateController
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.settings.CredentialStore
import lt.ekdev.learnunlock.session.SessionController
import lt.ekdev.learnunlock.session.SessionMode
import lt.ekdev.learnunlock.sync.SyncEngine

/** What [App] (and on Android the blocker) needs, built once per process by the platform entry point. */
class AppDependencies(
    val store: LocalStore,
    val engine: SyncEngine,
    val session: SessionController,
    /** Practice rounds for top-ups (FR-06). */
    val practice: SessionController,
    /** Redo rounds for cards without a real answer (FR-05). */
    val redo: SessionController,
    val gate: GateController,
    val focusGate: FocusGate,
) {
    companion object {
        /**
         * [scope] is the app's (never `GlobalScope`; give it a CoroutineExceptionHandler);
         * [dbDispatcher] runs the store's SQL. Starts the once-per-process sync (FR-19) and
         * the first gate refresh (FR-05).
         */
        fun create(
            driver: SqlDriver,
            credentials: CredentialStore,
            httpEngine: HttpClientEngine,
            dbDispatcher: CoroutineDispatcher,
            scope: CoroutineScope,
            focusGate: FocusGate,
        ): AppDependencies {
            val store = LocalStore(driver, dbDispatcher)
            val engine = SyncEngine(
                store = store,
                api = LearnApi(httpEngine),
                credentials = credentials,
                clock = Clock.System,
                zone = TimeZone.currentSystemDefault(),
                scope = scope,
            )
            engine.start()
            var gate: GateController? = null
            // Each recorded answer is pushed (FR-18, FR-19) and refreshes the gate (FR-05).
            val onReviewRecorded = {
                engine.requestSync(pull = false)
                gate?.let { g -> scope.launch { g.refresh() } }
                Unit
            }
            // Process scope, so rotation keeps a revealed card.
            fun controller(mode: SessionMode) = SessionController(
                store = store,
                clock = Clock.System,
                zone = TimeZone.currentSystemDefault(),
                scope = scope,
                mode = mode,
                onReviewRecorded = onReviewRecorded,
            )
            val session = controller(SessionMode.Daily)
            val practice = controller(SessionMode.Practice())
            val redo = controller(SessionMode.Redo)
            val gateController = GateController(
                store = store,
                session = session,
                clock = Clock.System,
                zoneOf = { TimeZone.currentSystemDefault() },
                scope = scope,
            )
            gate = gateController
            scope.launch { gateController.refresh() }
            // After every sync run: content, removed cards and pulled answers change the gate.
            scope.launch {
                engine.status
                    .map { it.running }
                    .distinctUntilChanged()
                    .drop(1)
                    .filter { running -> !running }
                    .collect { gateController.refresh() }
            }
            return AppDependencies(store, engine, session, practice, redo, gateController, focusGate)
        }
    }
}
