package lt.ekdev.learnunlock

import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.engine.HttpClientEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.blocker.BootClock
import lt.ekdev.learnunlock.blocker.FocusGate
import lt.ekdev.learnunlock.blocker.GateController
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.settings.CredentialStore
import lt.ekdev.learnunlock.grading.ApiExplainGrader
import lt.ekdev.learnunlock.domain.inbox.inboxCount
import lt.ekdev.learnunlock.inbox.InboxController
import lt.ekdev.learnunlock.media.DefaultLessonImageLoader
import lt.ekdev.learnunlock.media.ImageFetcher
import lt.ekdev.learnunlock.media.LessonImageLoader
import lt.ekdev.learnunlock.session.SessionController
import lt.ekdev.learnunlock.session.SessionMode
import lt.ekdev.learnunlock.speech.SpeechInput
import lt.ekdev.learnunlock.speech.TypeOnlySpeechInput
import lt.ekdev.learnunlock.share.ShareOutbox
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
    /** Image lessons' pictures (FR-23), on their own HTTP engine. */
    val imageLoader: LessonImageLoader,
    /** Speech for explain-back cards (FR-15): on-device only, or typing only. */
    val speech: SpeechInput,
    /** Links shared to the app, on their way to `POST /ingest` (FR-12). */
    val shares: ShareOutbox,
    /** The backend inbox: review drafts, approve or archive (FR-22). */
    val inbox: InboxController,
) {
    companion object {
        /**
         * [scope] is the app's (never `GlobalScope`; give it a CoroutineExceptionHandler) and
         * must run on the main thread: the [GateController] and the session controllers keep
         * plain fields and are called from the UI and the Android blocker on that thread.
         * [imageEngine] is a separate engine instance from [httpEngine]: image hosts never share
         * the backend client (FR-23). [dbDispatcher] runs the store's SQL; [bootClock] times emergency unlocks (FR-08); [clock] and [zoneOf] are replaced only by tests. Starts the once-per-process sync (FR-19) and
         * the first gate refresh (FR-05), and the first send of shared links (FR-12).
         */
        fun create(
            driver: SqlDriver,
            credentials: CredentialStore,
            httpEngine: HttpClientEngine,
            imageEngine: HttpClientEngine,
            dbDispatcher: CoroutineDispatcher,
            scope: CoroutineScope,
            focusGate: FocusGate,
            bootClock: BootClock,
            clock: Clock = Clock.System,
            zoneOf: () -> TimeZone = { TimeZone.currentSystemDefault() },
            speech: SpeechInput = TypeOnlySpeechInput,
        ): AppDependencies {
            val store = LocalStore(driver, dbDispatcher)
            val api = LearnApi(httpEngine)
            val engine = SyncEngine(
                store = store,
                api = api,
                credentials = credentials,
                clock = clock,
                zone = zoneOf(),
                scope = scope,
            )
            engine.start()
            // Set below, before any controller can record an answer (they need open() first).
            lateinit var gate: GateController
            // Each recorded answer is pushed (FR-18, FR-19) and refreshes the gate (FR-05).
            val onReviewRecorded = {
                engine.requestSync(pull = false)
                val g = gate
                scope.launch { g.refresh() }
                Unit
            }
            // Explain answers are graded by the backend (FR-15, FR-24), on the shared client.
            val grader = ApiExplainGrader(api, credentials)
            // Process scope, so rotation keeps a revealed card.
            fun controller(mode: SessionMode) = SessionController(
                store = store,
                clock = clock,
                zone = zoneOf(),
                scope = scope,
                mode = mode,
                onReviewRecorded = onReviewRecorded,
                grader = grader,
            )
            val session = controller(SessionMode.Daily)
            val practice = controller(SessionMode.Practice())
            val redo = controller(SessionMode.Redo)
            gate = GateController(
                store = store,
                session = session,
                clock = clock,
                zoneOf = zoneOf,
                scope = scope,
                bootClock = bootClock,
            )
            val gateController = gate
            scope.launch { gateController.refresh() }
            // After every sync run: content, removed cards and pulled answers change the gate.
            scope.launch {
                engine.runsFinished.drop(1).collect { gateController.refresh() }
            }
            // The same LearnApi as SyncEngine, ShareOutbox and ApiExplainGrader: one backend client.
            val inbox = InboxController(
                api = api,
                credentials = credentials,
                scope = scope,
                requestSync = { engine.requestSync(pull = true) },
                countInbox = { inboxCount(store.snapshot()) },
            )
            val imageLoader = DefaultLessonImageLoader(ImageFetcher(imageEngine))
            // Shared links (FR-12): sent once at start and after every successful sync.
            val shares = ShareOutbox(store, api, credentials, clock, scope, zoneOf)
            shares.followSyncs(engine.status)
            scope.launch { shares.flushQuietly() }
            return AppDependencies(store, engine, session, practice, redo, gateController, focusGate, imageLoader, speech, shares, inbox)
        }
    }
}
