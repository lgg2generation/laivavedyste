package lt.ekdev.learnunlock

import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.engine.HttpClientEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.settings.CredentialStore
import lt.ekdev.learnunlock.sync.SyncEngine

/** What [App] needs, built once per process by the platform entry point. */
class AppDependencies(
    val store: LocalStore,
    val engine: SyncEngine,
) {
    companion object {
        /**
         * [scope] is the app's (never `GlobalScope`; give it a CoroutineExceptionHandler);
         * [dbDispatcher] runs the store's SQL. Starts the once-per-process sync (FR-19).
         */
        fun create(
            driver: SqlDriver,
            credentials: CredentialStore,
            httpEngine: HttpClientEngine,
            dbDispatcher: CoroutineDispatcher,
            scope: CoroutineScope,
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
            return AppDependencies(store, engine)
        }
    }
}
