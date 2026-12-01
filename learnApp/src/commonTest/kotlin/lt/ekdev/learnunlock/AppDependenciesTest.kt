package lt.ekdev.learnunlock

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.blocker.FocusGate
import lt.ekdev.learnunlock.blocker.ProcessBootClock
import lt.ekdev.learnunlock.data.local.inMemoryDriver
import lt.ekdev.learnunlock.domain.blocker.GateState
import lt.ekdev.learnunlock.domain.inbox.InboxAction
import lt.ekdev.learnunlock.domain.inbox.InboxEvent
import lt.ekdev.learnunlock.domain.inbox.InboxPhase
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.domain.settings.Credentials
import lt.ekdev.learnunlock.sync.FakeCredentialStore
import lt.ekdev.learnunlock.testing.SessionDriver
import lt.ekdev.learnunlock.testing.StandardInbox
import lt.ekdev.learnunlock.testing.StandardStore
import lt.ekdev.learnunlock.testing.TestClock

/** FR-05: the app's wiring refreshes the gate after every recorded answer and every sync run; FR-22: it holds the inbox. */
class AppDependenciesTest {

    private val clock = TestClock(Instant.parse("2026-12-01T06:00:00Z"))

    private object NoBlocker : FocusGate {
        override val supported = false
        override fun isEnabled() = false
        override fun openServiceSettings() {}
        override fun openAppInfo() {}
    }

    // The app's scope on the test scheduler, so advanceUntilIdle runs its work; cancelled by
    // each test (the sync-run listener never ends).
    private fun TestScope.appScope() = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())

    private fun TestScope.deps(
        scope: CoroutineScope,
        // Not configured by default: a sync run ends at once, without HTTP.
        credentials: FakeCredentialStore = FakeCredentialStore(),
        httpEngine: MockEngine = MockEngine { respond("", HttpStatusCode.InternalServerError) },
    ): AppDependencies = AppDependencies.create(
        driver = inMemoryDriver(),
        credentials = credentials,
        httpEngine = httpEngine,
        imageEngine = MockEngine { respond("", HttpStatusCode.NotFound) },
        dbDispatcher = StandardTestDispatcher(testScheduler),
        scope = scope,
        focusGate = NoBlocker,
        bootClock = ProcessBootClock(),
        clock = clock,
        zoneOf = { StandardStore.vilnius },
    )

    @Test
    fun fr05_aRecordedAnswerRefreshesTheGate() = runTest {
        val app = appScope()
        val deps = deps(app)
        deps.store.replaceContent(
            StandardStore.topics, StandardStore.lessons, StandardStore.cards, StandardStore.history, maxReviews = 20,
        )
        advanceUntilIdle()
        assertEquals(GateState.LOCKED_SESSION, deps.gate.status.value.state)

        SessionDriver(this, deps.store, clock, existing = deps.session).runToEnd()
        advanceUntilIdle()

        assertEquals(GateState.OPEN, deps.gate.status.value.state)
        assertEquals(1_200_000L, deps.gate.status.value.remainingMs)
        app.cancel()
    }

    @Test
    fun fr05_aFinishedSyncRunRefreshesTheGate() = runTest {
        val app = appScope()
        val deps = deps(app)
        advanceUntilIdle()
        assertEquals(GateState.LOCKED_SESSION, deps.gate.status.value.state)

        // Written behind the gate's back; only a refresh can see it.
        deps.store.recordEmergencyUnlock(clock.now, clock.now + 5.minutes, "Instagram")
        advanceUntilIdle()
        assertEquals(GateState.LOCKED_SESSION, deps.gate.status.value.state)

        deps.engine.requestSync(pull = true)
        advanceUntilIdle()
        assertEquals(GateState.EMERGENCY, deps.gate.status.value.state)
        app.cancel()
    }

    @Test
    fun fr22_theGraphHasTheInboxAndItsHomeCount() = runTest {
        val app = appScope()
        val deps = deps(app)
        val inboxLessons = StandardStore.lessons.take(2).map { it.copy(status = LessonStatus.INBOX) }
        deps.store.replaceContent(
            StandardStore.topics, inboxLessons + StandardStore.lessons.drop(2), StandardStore.cards, StandardStore.history, maxReviews = 20,
        )
        advanceUntilIdle()
        assertEquals(0, deps.inbox.count.value)

        deps.inbox.refreshCount()

        assertEquals(2, deps.inbox.count.value)
        // Not configured: opening the inbox makes no request and says so.
        deps.inbox.send(InboxEvent.Load)
        advanceUntilIdle()
        assertEquals(InboxPhase.NotConfigured, deps.inbox.state.value.phase)
        app.cancel()
    }

    @Test
    fun fr22_anApprovedDraftIsFollowedByOneFullSync() = runTest {
        // Every request is recorded as "METHOD /path". A full pull starts with GET /topics; a
        // 500 there ends the run, so each full sync makes exactly one GET /topics.
        val seen = MutableStateFlow<List<String>>(emptyList())
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        val engine = MockEngine { request ->
            val line = "${request.method.value} ${request.url.encodedPath}"
            seen.update { it + line }
            when (line) {
                "GET /inbox" -> respond(StandardInbox.standard, HttpStatusCode.OK, json)
                "POST /inbox/${StandardInbox.P}/approve" -> respond(
                    StandardInbox.lesson(StandardInbox.P, "Approved", "2026-12-01T10:00:00Z", status = "active"),
                    HttpStatusCode.OK,
                    json,
                )
                else -> respond("", HttpStatusCode.InternalServerError)
            }
        }
        fun pulls() = seen.value.count { it == "GET /topics" }
        val app = appScope()
        val deps = deps(app, FakeCredentialStore(Credentials(StandardInbox.URL, StandardInbox.TOKEN)), engine)
        // The once-per-process sync at start.
        seen.first { list -> list.count { it == "GET /topics" } == 1 }
        settle()
        assertEquals(1, pulls())

        deps.inbox.send(InboxEvent.Load)
        deps.inbox.state.first { (it.phase as? InboxPhase.Loaded)?.refreshing == false }
        deps.inbox.send(InboxEvent.Act(StandardInbox.P, InboxAction.APPROVE))
        deps.inbox.state.first { it.pending.isEmpty() }
        seen.first { list -> list.count { it == "GET /topics" } == 2 }
        settle()

        assertEquals(2, pulls())
        val afterApprove = seen.value.dropWhile { it != "POST /inbox/${StandardInbox.P}/approve" }
        assertEquals(listOf("POST /inbox/${StandardInbox.P}/approve", "GET /topics"), afterApprove)
        app.cancel()
    }

    /** Lets work on the MockEngine's threads finish when a test checks that nothing more happens. */
    private suspend fun TestScope.settle() {
        repeat(10) {
            testScheduler.advanceUntilIdle()
            withContext(Dispatchers.Default) { delay(10) }
        }
        testScheduler.advanceUntilIdle()
    }
}
