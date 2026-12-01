package lt.ekdev.learnunlock.domain.fsrs

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.datetime.Instant

class FsrsTest {

    private val t0 = Instant.parse("2026-12-01T06:00:00Z")

    private fun newCard() = FsrsCard(
        state = CardState.NEW, step = null, stability = null, difficulty = null,
        due = Instant.parse("2026-12-01T05:00:00Z"), lastReview = null, reps = 0, lapses = 0,
    )

    private fun assertClose(expected: Double, actual: Double?, what: String) {
        assertTrue(actual != null && abs(expected - actual) <= 1e-9, "$what: expected $expected, was $actual")
    }

    @Test
    fun fr10_kotlinPortRejectsABadRating() {
        assertFailsWith<IllegalArgumentException> { Fsrs.reviewCard(newCard(), 0, t0) }
        assertFailsWith<IllegalArgumentException> { Fsrs.reviewCard(newCard(), 5, t0) }
    }

    /** FR-02 "New card rated Good enters learning", at function level. */
    @Test
    fun fr10_newCardRatedGoodEntersLearning() {
        val result = Fsrs.reviewCard(newCard(), Fsrs.GOOD, t0)

        assertEquals(CardState.LEARNING, result.state)
        assertEquals(1, result.step)
        assertClose(2.3065, result.stability, "stability")
        assertClose(2.118103970459016, result.difficulty, "difficulty")
        assertEquals(Instant.parse("2026-12-01T06:10:00Z"), result.due)
        assertEquals(t0, result.lastReview)
        assertEquals(1, result.reps)
        assertEquals(0, result.lapses)
    }

    /** FR-02 "Again sends a review card to relearning", at function level. */
    @Test
    fun fr10_againSendsAReviewCardToRelearning() {
        val card = FsrsCard(
            state = CardState.REVIEW, step = null, stability = 10.0, difficulty = 5.0,
            due = t0, lastReview = Instant.parse("2026-11-21T06:00:00Z"), reps = 4, lapses = 0,
        )

        val result = Fsrs.reviewCard(card, Fsrs.AGAIN, t0)

        assertEquals(CardState.RELEARNING, result.state)
        assertEquals(0, result.step)
        assertClose(1.3919869729546932, result.stability, "stability")
        assertClose(8.341762369296838, result.difficulty, "difficulty")
        assertEquals(Instant.parse("2026-12-01T06:10:00Z"), result.due)
        assertEquals(t0, result.lastReview)
        assertEquals(5, result.reps)
        assertEquals(1, result.lapses)
    }
}
