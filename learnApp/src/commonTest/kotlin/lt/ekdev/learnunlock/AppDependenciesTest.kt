package lt.ekdev.learnunlock

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.blocker.FocusGate
import lt.ekdev.learnunlock.data.local.inMemoryDriver
import lt.ekdev.learnunlock.domain.blocker.GateState
import lt.ekdev.learnunlock.sync.FakeCredentialStore
import lt.ekdev.learnunlock.testing.SessionDriver
import lt.ekdev.learnunlock.testing.StandardStore
import lt.ekdev.learnunlock.testing.TestClock

/** FR-05: the app's wiring refreshes the gate after every recorded answer and every sync run. */
class AppDependenciesTest {

    private val clock = TestClock(Instant.parse("2026-12-01T06:00:00Z"))

    private object NoBlocker : FocusGate {
        override val supported = false
        override fun isEnabled() = false
        override fun openServiceSettings() {}
        override fun openAppInfo() {}
    }

    private fun TestScope.deps(): AppDependencies = AppDependencies.create(
        driver = inMemoryDriver(),
        credentials = FakeCredentialStore(), // not configured: a sync run ends at once, without HTTP
        httpEngine = MockEngine { respond("", HttpStatusCode.InternalServerError) },
        dbDispatcher = StandardTestDispatcher(testScheduler),
        scope = backgroundScope,
        focusGate = NoBlocker,
        clock = clock,
        zoneOf = { StandardStore.vilnius },
    )

    @Test
    fun fr05_aRecordedAnswerRefreshesTheGate() = runTest {
        val deps = deps()
        deps.store.replaceContent(
            StandardStore.topics, StandardStore.lessons, StandardStore.cards, StandardStore.history, maxReviews = 20,
        )
        advanceUntilIdle()
        assertEquals(GateState.LOCKED_SESSION, deps.gate.status.value.state)

        SessionDriver(this, deps.store, clock, existing = deps.session).runToEnd()
        advanceUntilIdle()

        assertEquals(GateState.OPEN, deps.gate.status.value.state)
        assertEquals(1_200_000L, deps.gate.status.value.remainingMs)
    }

    @Test
    fun fr05_aFinishedSyncRunRefreshesTheGate() = runTest {
        val deps = deps()
        advanceUntilIdle()
        assertEquals(GateState.LOCKED_SESSION, deps.gate.status.value.state)

        // Written behind the gate's back; only a refresh can see it.
        deps.store.recordEmergencyUnlock(clock.now, clock.now + 5.minutes, "Instagram")
        advanceUntilIdle()
        assertEquals(GateState.LOCKED_SESSION, deps.gate.status.value.state)

        deps.engine.requestSync(pull = true)
        advanceUntilIdle()
        assertEquals(GateState.EMERGENCY, deps.gate.status.value.state)
    }
}
