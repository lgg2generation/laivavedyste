package lt.ekdev.learnunlock.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.domain.session.SessionPlan
import lt.ekdev.learnunlock.domain.session.SessionState
import lt.ekdev.learnunlock.testing.SessionDriver
import lt.ekdev.learnunlock.testing.StandardStore
import lt.ekdev.learnunlock.testing.standardStore
import lt.ekdev.learnunlock.testing.TestClock

/** FR-05, FR-06: practice and redo rounds on the standard store; the daily plan stays as it was. */
class SessionControllerRoundsTest {

    private val clock = TestClock(Instant.parse("2026-12-01T06:00:00Z"))

    @Test
    fun fr06_practiceAnswersCountAndLeaveTheDailyPlanAlone() = runTest {
        val store = standardStore(StandardStore.extraQ(5))
        val daily = SessionDriver(this, store, clock)
        daily.runToEnd()
        val dailyPlan = assertNotNull(daily.plan(SessionPlan.META_KEY))
        val queuedBefore = store.queued().size

        clock.now = Instant.parse("2026-12-01T06:05:00Z")
        val practice = SessionDriver(this, store, clock, SessionMode.Practice())
        val shown = practice.runToEnd()

        assertEquals(listOf("q1", "q2", "q3", "q4", "q5"), shown)
        assertEquals(listOf("q1", "q2", "q3", "q4", "q5"), assertNotNull(practice.plan(SessionMode.PRACTICE_META_KEY)).reviewCardIds)
        assertEquals(dailyPlan, daily.plan(SessionPlan.META_KEY))
        assertEquals(queuedBefore + 5, store.queued().size)
        assertEquals(SessionState.Complete(nothingToLearn = false), practice.state)
        // progressToday() of a practice controller is still the daily plan's.
        assertEquals(dailyPlan.reviewCardIds, assertNotNull(practice.controller.progressToday()).plan.reviewCardIds)
    }

    @Test
    fun fr06_reopeningPracticeGivesAFreshPick() = runTest {
        val store = standardStore(StandardStore.extraQ(7))
        SessionDriver(this, store, clock).runToEnd()

        clock.now += 1.minutes
        val practice = SessionDriver(this, store, clock, SessionMode.Practice())
        practice.runToEnd()
        assertEquals(listOf("q1", "q2", "q3", "q4", "q5"), practice.plan(SessionMode.PRACTICE_META_KEY)?.reviewCardIds)
        clock.now += 1.minutes
        practice.runToEnd()
        assertEquals(listOf("q6", "q7"), practice.plan(SessionMode.PRACTICE_META_KEY)?.reviewCardIds)
        clock.now += 1.minutes
        practice.open()
        assertEquals(SessionState.Complete(nothingToLearn = true), practice.state)
    }

    @Test
    fun fr05_aRedoRoundHoldsTheCardsWithoutARealAnswer() = runTest {
        val store = standardStore()
        val daily = SessionDriver(this, store, clock)
        daily.runToEnd { id -> if (id in setOf("x1", "x2", "y1", "l1")) null else "x" }
        val dailyPlan = assertNotNull(daily.plan(SessionPlan.META_KEY))
        val queuedBefore = store.queued().size

        clock.now += 1.minutes
        val redo = SessionDriver(this, store, clock, SessionMode.Redo)
        val shown = redo.runToEnd()

        assertEquals(listOf("x1", "x2", "y1", "l1"), assertNotNull(redo.plan(SessionMode.REDO_META_KEY)).reviewCardIds)
        assertEquals(setOf("x1", "x2", "y1", "l1"), shown.toSet())
        assertEquals(dailyPlan, daily.plan(SessionPlan.META_KEY))
        assertEquals(queuedBefore + 4, store.queued().size)
    }

    @Test
    fun fr05_aRedoRoundIsPickedAgainWhenItDidNotHelp() = runTest {
        val store = standardStore()
        SessionDriver(this, store, clock).runToEnd { id -> if (id == "x1" || id == "l1") null else "x" }

        clock.now += 1.minutes
        val redo = SessionDriver(this, store, clock, SessionMode.Redo)
        redo.runToEnd { id -> if (id == "x1") null else "x" }
        assertEquals(listOf("x1", "l1"), redo.plan(SessionMode.REDO_META_KEY)?.reviewCardIds)

        clock.now += 1.minutes
        assertEquals(listOf("x1"), redo.runToEnd())
        assertEquals(listOf("x1"), redo.plan(SessionMode.REDO_META_KEY)?.reviewCardIds)

        clock.now += 1.minutes
        redo.open()
        assertEquals(SessionState.Complete(nothingToLearn = true), redo.state)
    }
}
