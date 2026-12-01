package lt.ekdev.learnunlock.domain.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.Instant

/** FR-18: which plan cards are settled, the display order, and when the session is complete. */
class SessionProgressTest {

    private val start = Instant.parse("2026-12-01T06:00:00Z")
    private val plan = SessionPlan("2026-12-01", start.toEpochMilliseconds(), listOf("a", "b"), "L", listOf("c"))
    private val cards = mapOf(
        "a" to PhaseCard("a", "X", isChoice = false),
        "b" to PhaseCard("b", "X", isChoice = false),
        "c" to PhaseCard("c", "L", isChoice = false),
    )
    private var seq = 0

    private fun answer(
        card: String,
        rating: Int,
        minute: Int,
        state: SyncState = SyncState.QUEUED,
        at: Instant = Instant.parse("2026-12-01T06:${minute.toString().padStart(2, '0')}:00Z"),
    ) = SnapshotReview("r${seq++}", card, at, state, rating, tooFast = false, answerMode = "typed")

    private fun complete(
        answers: List<SnapshotReview>,
        read: Boolean,
        lessons: Set<String> = setOf("X", "L"),
        p: SessionPlan = plan,
    ) = SessionProgress.of(
        if (read) p.copy(lessonReadAtMs = start.toEpochMilliseconds() + 1) else p,
        cards,
        lessons,
        answers,
    ).isComplete

    @Test
    fun fr18_whenTheSessionIsComplete() {
        val case2 = listOf(answer("a", 3, 1), answer("b", 1, 2), answer("c", 3, 3))
        val hard = answer("b", 2, 4)
        val case3 = case2 + hard
        val case5 = listOf(answer("a", 3, 1), answer("c", 3, 2), answer("b", 1, 3), answer("b", 1, 4), answer("b", 1, 5))
        val case6 = case2 + hard.copy(syncState = SyncState.REJECTED)
        val case7 = case2 + hard.copy(reviewedAt = Instant.parse("2026-12-01T05:59:00Z"))

        assertEquals(
            listOf(false, false, true, false, true, false, false, true, true),
            listOf(
                complete(emptyList(), read = false),
                complete(case2, read = true),
                complete(case3, read = true),
                complete(case3, read = false),
                complete(case5, read = true),
                complete(case6, read = true),
                complete(case7, read = true),
                complete(case3, read = false, lessons = setOf("X")),
                complete(case6, read = true, p = plan.copy(completedAtMs = 1L)),
            ),
        )
    }

    @Test
    fun fr18_anEmptyPlanIsComplete() {
        val empty = SessionPlan("2026-12-01", 0L, emptyList(), null, emptyList())

        val progress = SessionProgress.of(empty, emptyMap(), emptySet(), emptyList())

        assertEquals(true, progress.isComplete)
        assertNull(progress.next())
        assertEquals(Phase.COMPLETE, progress.phase)
    }

    @Test
    fun fr18_reviewsInterleaveByLessonAndChoiceCardsComeFirst() {
        val p = SessionPlan("2026-12-01", 0L, listOf("A1", "A2", "A3", "B1"), "L", listOf("l1", "l2"))
        val held = mapOf(
            "A1" to PhaseCard("A1", "A", false),
            "A2" to PhaseCard("A2", "A", false),
            "A3" to PhaseCard("A3", "A", false),
            "B1" to PhaseCard("B1", "B", false),
            "l1" to PhaseCard("l1", "L", false),
            "l2" to PhaseCard("l2", "L", true),
        )

        val progress = SessionProgress.of(p, held, setOf("A", "B", "L"), emptyList())

        assertEquals(listOf("A1", "B1", "A2", "A3"), progress.reviewQueue)
        assertEquals(listOf("l2", "l1"), progress.lessonCardQueue)
        assertEquals(NextItem.Card("A1", Phase.REVIEWS), progress.next())

        val choiceFirst = SessionProgress.of(
            p,
            held + ("A3" to PhaseCard("A3", "A", true)),
            setOf("A", "B", "L"),
            emptyList(),
        )
        assertEquals(listOf("A3", "A1", "B1", "A2"), choiceFirst.reviewQueue)
    }

    @Test
    fun fr18_orderStaysPutAndAgainGoesToTheEnd() {
        val p = SessionPlan("2026-12-01", start.toEpochMilliseconds(), listOf("x1", "x2", "y1"), null, emptyList())
        val held = mapOf(
            "x1" to PhaseCard("x1", "X", false),
            "x2" to PhaseCard("x2", "X", false),
            "y1" to PhaseCard("y1", "Y", false),
        )

        val afterGood = SessionProgress.of(p, held, setOf("X", "Y"), listOf(answer("x1", 3, 1)))
        assertEquals(listOf("y1", "x2"), afterGood.reviewQueue)

        val afterAgain = SessionProgress.of(p, held, setOf("X", "Y"), listOf(answer("x1", 1, 1), answer("y1", 1, 2)))
        assertEquals(listOf("x2", "x1", "y1"), afterAgain.reviewQueue)
        assertEquals(0, afterAgain.settledCount)
        assertEquals(3, afterAgain.totalCount)
    }

    @Test
    fun fr18_lessonComesAfterReviewsAndBeforeItsCards() {
        val answers = listOf(answer("a", 3, 1), answer("b", 4, 2))

        val unread = SessionProgress.of(plan, cards, setOf("X", "L"), answers)
        assertEquals(NextItem.Lesson("L"), unread.next())
        assertEquals(Phase.LESSON, unread.phase)

        val read = SessionProgress.of(plan.copy(lessonReadAtMs = 1L), cards, setOf("X", "L"), answers)
        assertEquals(NextItem.Card("c", Phase.LESSON_CARDS), read.next())
        assertEquals(2, read.settledCount)
        assertEquals(3, read.totalCount)

        // A lesson with no cards today is skipped.
        val noCards = SessionProgress.of(plan.copy(lessonCardIds = emptyList()), cards, setOf("X", "L"), answers)
        assertEquals(true, noCards.isComplete)
    }

    @Test
    fun fr18_aRemovedCardIsSettled() {
        val progress = SessionProgress.of(plan.copy(lessonReadAtMs = 1L), cards - "a", setOf("X", "L"), emptyList())

        assertEquals(listOf("b"), progress.reviewQueue)
        assertEquals(1, progress.reviewsSettled)
    }

    @Test
    fun fr18_choiceOptionsValidity() {
        val mc = CARD_TYPE_MULTIPLE_CHOICE
        assertEquals(listOf("stdio", "HTTP+SSE", "gRPC"), choiceOptions(mc, "[\"stdio\", \"HTTP+SSE\", \"gRPC\"]", "stdio"))
        assertNull(choiceOptions(mc, "[\"only\"]", "only"))
        assertNull(choiceOptions(mc, "[\"a\", \"a\", \"b\"]", "a"))
        assertNull(choiceOptions(mc, "[\"a\", \"b\"]", "c"))
        assertNull(choiceOptions(mc, "not json", "a"))
        assertNull(choiceOptions(mc, "[\"a\", 1]", "a"))
        assertNull(choiceOptions(mc, "{\"a\": \"b\"}", "a"))
        assertNull(choiceOptions(mc, null, "a"))
        assertNull(choiceOptions(mc, "[\"a\", \"b\"]", null))
        assertNull(choiceOptions("recall", "[\"a\", \"b\"]", "a"))
    }
}
