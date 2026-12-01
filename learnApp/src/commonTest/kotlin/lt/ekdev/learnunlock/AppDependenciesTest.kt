package lt.ekdev.learnunlock

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.blocker.FocusGate
import lt.ekdev.learnunlock.blocker.ProcessBootClock
import lt.ekdev.learnunlock.data.local.inMemoryDriver
import lt.ekdev.learnunlock.domain.blocker.GateState
import lt.ekdev.learnunlock.domain.inbox.InboxEvent
import lt.ekdev.learnunlock.domain.inbox.InboxPhase
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.sync.FakeCredentialStore
import lt.ekdev.learnunlock.testing.SessionDriver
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

    private fun TestScope.deps(scope: CoroutineScope): AppDependencies = AppDependencies.create(
        driver = inMemoryDriver(),
        credentials = FakeCredentialStore(), // not configured: a sync run ends at once, without HTTP
        httpEngine = MockEngine { respond("", HttpStatusCode.InternalServerError) },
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
}
