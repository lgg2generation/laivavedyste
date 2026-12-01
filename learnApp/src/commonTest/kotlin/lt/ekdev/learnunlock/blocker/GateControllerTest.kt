package lt.ekdev.learnunlock.blocker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.domain.blocker.DailyUsage
import lt.ekdev.learnunlock.domain.blocker.GateState
import lt.ekdev.learnunlock.domain.blocker.GateStatus
import lt.ekdev.learnunlock.domain.session.SessionPlan
import lt.ekdev.learnunlock.session.SessionMode
import lt.ekdev.learnunlock.testing.SessionDriver
import lt.ekdev.learnunlock.testing.StandardStore
import lt.ekdev.learnunlock.testing.TestClock
import lt.ekdev.learnunlock.testing.standardStore

/** FR-05, FR-06, FR-08: the gate controller on the standard store with a test clock. */
class GateControllerTest {

    private val clock = TestClock(Instant.parse("2026-12-01T06:00:00Z"))
    private fun t(iso: String) = Instant.parse(iso)

    /** Boot clock the test moves; [bootId] changes on a "reboot". */
    private class FakeBootClock(var elapsed: Long = 1_000_000L, override var bootId: String = "boot-7") : BootClock {
        override fun elapsedMs(): Long = elapsed
    }

    private val boot = FakeBootClock()

    private inner class Harness(val scope: TestScope, val store: LocalStore) {
        val daily = SessionDriver(scope, store, clock)
        var gate = newGate()

        fun newGate() = GateController(store, daily.controller, clock, { StandardStore.vilnius }, scope, boot)

        suspend fun refresh(): GateStatus {
            gate.refresh()
            scope.advanceUntilIdle()
            return gate.status.value
        }

        fun report(ms: Long, times: Int = 1) {
            repeat(times) { gate.reportForegroundUse(ms) }
            scope.advanceUntilIdle()
        }

        /** Today's session answered right and the lesson read; the gate refreshed: OPEN. */
        suspend fun passGate(): GateStatus {
            daily.runToEnd()
            val status = refresh()
            assertEquals(GateState.OPEN, status.state)
            return status
        }

        fun round(mode: SessionMode): SessionDriver = SessionDriver(scope, store, clock, mode)
    }

    private suspend fun TestScope.harness(extraQ: Int = 0) =
        Harness(this, standardStore(StandardStore.extraQ(extraQ)))

    private fun assertOpen(status: GateStatus, remainingMs: Long) {
        assertEquals(GateState.OPEN, status.state)
        assertEquals(remainingMs, status.remainingMs)
    }

    @Test
    fun fr05_finishingTheSessionOpensTheGate() = runTest {
        val h = harness()
        val before = h.refresh()
        assertEquals(GateState.LOCKED_SESSION, before.state)
        assertEquals(0, before.settled)
        assertEquals(0, before.total)

        h.daily.runToEnd()
        assertOpen(h.refresh(), 1_200_000)
    }

    @Test
    fun fr05_aRedoRoundOpensTheGate() = runTest {
        val h = harness()
        h.daily.runToEnd { id -> if (id in setOf("x1", "x2", "y1", "l1")) null else "x" }
        val locked = h.refresh()
        assertEquals(GateState.LOCKED_REDO, locked.state)
        assertEquals(4, locked.redoCount)
        val dailyPlan = h.daily.plan(SessionPlan.META_KEY)

        clock.now += 1.minutes
        val redo = h.round(SessionMode.Redo)
        redo.runToEnd()
        assertEquals(listOf("x1", "x2", "y1", "l1"), redo.plan(SessionMode.REDO_META_KEY)?.reviewCardIds)
        assertEquals(dailyPlan, h.daily.plan(SessionPlan.META_KEY))
        val after = h.refresh()
        assertOpen(after, 1_200_000)
        assertEquals(0, after.halvesTowardNext)
    }

    @Test
    fun fr06_practiceAnswersCountAndLeaveTheDailyPlanAlone() = runTest {
        val h = harness(extraQ = 5)
        h.passGate()
        clock.now = t("2026-12-01T06:05:00Z")
        h.round(SessionMode.Practice()).runToEnd()
        assertOpen(h.refresh(), 2_400_000)
    }

    @Test
    fun fr06_timeIsUsedOnlyWhileABlockedAppIsInFront() = runTest {
        val h = harness()
        h.passGate()
        h.report(60_000, times = 5)
        assertOpen(h.gate.status.value, 900_000)
        clock.now += 1.hours
        assertOpen(h.gate.statusAt(clock.now), 900_000)
        h.report(-5_000)
        h.report(90_000)
        assertOpen(h.gate.status.value, 840_000)
    }

    @Test
    fun fr06_outOfTimeLocksAgainUntilTheNextTopUp() = runTest {
        val h = harness(extraQ = 5)
        h.passGate()
        h.report(60_000, times = 20)
        val out = h.gate.status.value
        assertEquals(GateState.OUT_OF_TIME, out.state)
        assertEquals(0L, out.remainingMs)
        assertEquals(0, out.halvesTowardNext)
        assertFalse(out.allowsBlocked)

        clock.now += 1.minutes
        h.round(SessionMode.Practice()).runToEnd()
        assertOpen(h.refresh(), 1_200_000)
    }

    @Test
    fun fr06_usageSurvivesARestartAndResetsAtMidnight() = runTest {
        val h = harness()
        h.passGate()
        h.report(60_000, times = 3)
        h.gate.flush()

        h.gate = h.newGate()
        assertOpen(h.refresh(), 1_020_000)
        assertEquals(DailyUsage(LocalDate(2026, 12, 1), 180_000), DailyUsage.decode(h.store.metaValue(DailyUsage.META_KEY)))
        assertEquals(
            DailyUsage(LocalDate(2026, 12, 2), 10_000),
            DailyUsage.add(DailyUsage(LocalDate(2026, 12, 1), 180_000), 10_000, t("2026-12-01T22:00:30Z"), StandardStore.vilnius),
        )
    }

    @Test
    fun fr06_flushWritesShortUse() = runTest {
        val h = harness()
        h.passGate()
        h.report(10_000)
        val first = h.gate

        h.gate = h.newGate()
        assertOpen(h.refresh(), 1_200_000)

        first.flush()
        h.gate = h.newGate()
        assertOpen(h.refresh(), 1_190_000)
    }

    @Test
    fun fr06_onlyOpenTimeIsCharged() = runTest {
        // (2) LOCKED_SESSION
        val h = harness()
        assertEquals(GateState.LOCKED_SESSION, h.refresh().state)
        h.report(60_000)
        assertEquals(0L, h.gate.status.value.usedMs)

        // (1) EMERGENCY
        assertTrue(h.gate.startEmergency("Instagram"))
        assertEquals(GateState.EMERGENCY, h.gate.status.value.state)
        h.report(60_000)
        assertEquals(0L, h.gate.status.value.usedMs)

        // (3) OUT_OF_TIME
        clock.now += 10.minutes
        h.passGate()
        h.report(60_000, times = 20)
        assertEquals(GateState.OUT_OF_TIME, h.gate.status.value.state)
        val used = h.gate.status.value.usedMs
        h.report(60_000)
        assertEquals(used, h.gate.status.value.usedMs)
    }

    @Test
    fun fr08_anEmergencyUnlockOpensForFiveMinutesAndIsLogged() = runTest {
        val h = harness()
        assertEquals(GateState.LOCKED_SESSION, h.refresh().state)

        assertTrue(h.gate.startEmergency("Instagram"))

        val row = h.store.emergencyUnlocks().single()
        assertEquals(t("2026-12-01T06:00:00Z"), row.startedAt)
        assertEquals(t("2026-12-01T06:05:00Z"), row.endsAt)
        assertEquals("Instagram", row.label)
        val during = h.gate.statusAt(t("2026-12-01T06:04:59Z"))
        assertEquals(GateState.EMERGENCY, during.state)
        assertEquals(2, during.emergenciesLeft)
        assertEquals(GateState.LOCKED_SESSION, h.gate.statusAt(t("2026-12-01T06:05:00Z")).state)
    }

    @Test
    fun fr08_anUnknownLabelIsNotLogged() = runTest {
        val h = harness()
        assertTrue(h.gate.startEmergency("https://instagram.com/secret"))
        assertEquals(GateController.UNKNOWN_LABEL, h.store.emergencyUnlocks().single().label)
    }

    @Test
    fun fr08_threeInSevenDays() = runTest {
        val h = harness()
        for (day in listOf("2026-11-30", "2026-12-01", "2026-12-02")) {
            val start = t("${day}T06:00:00Z")
            h.store.recordEmergencyUnlock(start, start + 5.minutes, "Instagram")
        }
        clock.now = t("2026-12-03T06:00:00Z")

        assertFalse(h.gate.startEmergency("Instagram"))
        assertEquals(3, h.store.emergencyUnlocks().size)
        val status = h.gate.status.value
        assertEquals(GateState.LOCKED_SESSION, status.state)
        assertEquals(0, status.emergenciesLeft)
        assertEquals(t("2026-12-07T06:00:00Z"), status.nextEmergencyAt)

        clock.now = t("2026-12-07T06:00:00Z")
        assertTrue(h.gate.startEmergency("Instagram"))
        assertEquals(4, h.store.emergencyUnlocks().size)
    }

    @Test
    fun fr08_notWhileTheGateIsOpenOrAnotherEmergencyRuns() = runTest {
        val open = harness()
        open.passGate()
        assertFalse(open.gate.startEmergency("Instagram"))
        assertEquals(0, open.store.emergencyUnlocks().size)

        val running = harness()
        assertTrue(running.gate.startEmergency("Instagram"))
        clock.now += 2.minutes
        assertFalse(running.gate.startEmergency("YouTube"))
        assertEquals(1, running.store.emergencyUnlocks().size)
    }

    @Test
    fun fr08_aClockMovedBackDoesNotGiveUnlocksBack() = runTest {
        val h = harness()
        for (hour in listOf("06", "07", "08")) {
            val start = t("2026-12-10T$hour:00:00Z")
            h.store.recordEmergencyUnlock(start, start + 5.minutes, "Instagram")
        }
        assertFalse(h.gate.startEmergency("Instagram"))
        assertEquals(3, h.store.emergencyUnlocks().size)
        assertNotNull(h.gate.status.value.nextEmergencyAt)
    }

    @Test
    fun fr05_midnightLocksWithoutAStoreRead() = runTest {
        val h = harness()
        h.passGate()
        assertEquals(GateState.LOCKED_SESSION, h.gate.statusAt(t("2026-12-01T22:00:00Z")).state)
    }

    @Test
    fun fr06_fifteenSecondsOfUseAreWrittenWithoutAFlush() = runTest {
        val h = harness()
        h.passGate()
        h.report(15_000)

        h.gate = h.newGate()
        assertOpen(h.refresh(), 1_185_000)
    }

    @Test
    fun fr08_anEmergencyEndsByTheMonotonicClockWhenTheWallClockIsMovedBack() = runTest {
        val h = harness()
        assertTrue(h.gate.startEmergency("Instagram"))

        // Five real minutes pass, but the wall clock was set back and shows 06:01.
        boot.elapsed += 5.minutes.inWholeMilliseconds
        clock.now = t("2026-12-01T06:01:00Z")

        assertEquals(GateState.LOCKED_SESSION, h.gate.statusAt(clock.now).state)
    }

    @Test
    fun fr08_restartingAfterMovingTheClockBackDoesNotRestoreAnEmergency() = runTest {
        val h = harness()
        assertTrue(h.gate.startEmergency("Instagram"))
        clock.now = t("2026-12-01T06:01:00Z") // the wall clock shows 06:01 from here on

        // Restart on the same boot, one real minute later: the unlock still runs.
        boot.elapsed += 1.minutes.inWholeMilliseconds
        h.gate = h.newGate()
        assertEquals(GateState.EMERGENCY, h.refresh().state)

        // Restart on the same boot, five real minutes after the start: it has ended.
        boot.elapsed += 4.minutes.inWholeMilliseconds
        h.gate = h.newGate()
        assertEquals(GateState.LOCKED_SESSION, h.refresh().state)

        // Restart after a reboot (time since boot starts again): it has ended.
        boot.bootId = "boot-8"
        boot.elapsed = 10_000L
        h.gate = h.newGate()
        assertEquals(GateState.LOCKED_SESSION, h.refresh().state)
    }
}
