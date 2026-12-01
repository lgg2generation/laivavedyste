package lt.ekdev.learnunlock.domain.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate

/** FR-18: the day's session plan — created from a build, extended, stored as JSON. */
class SessionPlanTest {

    private val now = Instant.parse("2026-12-01T06:00:00Z")

    private fun session(reviews: List<String>, lesson: String?, lessonCards: List<String> = emptyList()) = Session(
        date = LocalDate(2026, 12, 1),
        dayStart = Instant.parse("2026-11-30T22:00:00Z"),
        dayEnd = Instant.parse("2026-12-01T22:00:00Z"),
        reviews = reviews,
        reviewsDueTotal = reviews.size,
        reviewsDoneToday = 0,
        newLesson = lesson?.let { NewLesson(it, lessonCards) },
    )

    @Test
    fun fr18_planFromABuild() {
        val plan = SessionPlan.from(session(listOf("x1", "x2", "y1"), "L", listOf("l1", "l2")), now)

        assertEquals(
            SessionPlan("2026-12-01", now.toEpochMilliseconds(), listOf("x1", "x2", "y1"), "L", listOf("l1", "l2")),
            plan,
        )
        assertTrue(SessionPlan.from(session(emptyList(), null), now).isEmpty)
    }

    @Test
    fun fr18_extendingThePlanKeepsItsOwnLesson() {
        val plan = SessionPlan.from(session(listOf("x1"), "L", listOf("l1", "l2")), now)

        val sameLesson = plan.extendedWith(session(listOf("x1", "w"), "L", listOf("l1", "l2", "l3")))
        assertEquals(listOf("x1", "w"), sameLesson.reviewCardIds)
        assertEquals("L", sameLesson.lessonId)
        assertEquals(listOf("l1", "l2", "l3"), sameLesson.lessonCardIds)

        val otherLesson = plan.extendedWith(session(listOf("x1"), "M", listOf("m1")))
        assertEquals("L", otherLesson.lessonId)
        assertEquals(listOf("l1", "l2"), otherLesson.lessonCardIds)
        assertEquals(listOf("x1"), otherLesson.reviewCardIds)

        // Extending never removes an id, and keeps the start time.
        val shrunk = plan.extendedWith(session(emptyList(), null))
        assertEquals(plan, shrunk)
    }

    @Test
    fun fr18_anEmptyPlanAdoptsContentThatArrivesLater() {
        val empty = SessionPlan.from(session(emptyList(), null), now)

        val extended = empty.extendedWith(session(listOf("x1", "x2", "y1"), "L", listOf("l1", "l2")))

        assertEquals(listOf("x1", "x2", "y1"), extended.reviewCardIds)
        assertEquals("L", extended.lessonId)
        assertEquals(listOf("l1", "l2"), extended.lessonCardIds)
        assertEquals(now.toEpochMilliseconds(), extended.startedAtMs)
    }

    @Test
    fun fr18_aCompletedPlanIsNotExtended() {
        val plan = SessionPlan.from(session(listOf("x1"), "L", listOf("l1")), now).copy(completedAtMs = 1L)

        assertEquals(plan, plan.extendedWith(session(listOf("x1", "w"), "L", listOf("l1", "l3"))))
    }

    @Test
    fun fr18_planRoundTripsAndGarbageDecodesToNull() {
        val plan = SessionPlan("2026-12-01", 5L, listOf("a"), "L", listOf("c"), lessonReadAtMs = 7L, completedAtMs = 9L)

        assertEquals(plan, SessionPlan.decode(plan.encode()))
        assertNull(SessionPlan.decode(null))
        assertNull(SessionPlan.decode("not json"))
        assertNull(SessionPlan.decode("{\"date\":\"2026-12-01\"}"))
        assertNull(SessionPlan.decode("[1,2]"))
    }
}
