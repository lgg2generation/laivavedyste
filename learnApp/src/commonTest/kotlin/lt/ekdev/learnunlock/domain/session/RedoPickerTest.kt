package lt.ekdev.learnunlock.domain.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.domain.fsrs.CardState

/** FR-05: a redo round holds today's plan cards that still lack a real answer, in plan order. */
class RedoPickerTest {

    private val zone = TimeZone.of("Europe/Vilnius")
    private val created = Instant.parse("2026-11-01T10:00:00Z")
    private val start = Instant.parse("2026-12-01T05:30:00Z")
    private val now = Instant.parse("2026-12-01T06:30:00Z")

    private val plan = SessionPlan(
        date = "2026-12-01",
        startedAtMs = start.toEpochMilliseconds(),
        reviewCardIds = listOf("x2", "x1", "y1"),
        lessonId = "L",
        lessonCardIds = listOf("l1", "l2"),
        completedAtMs = Instant.parse("2026-12-01T06:00:00Z").toEpochMilliseconds(),
    )

    private fun card(id: String) = SnapshotCard(id, "X", CardState.REVIEW, created, created, "recall", "a", null)

    private fun answer(card: String, at: String, text: Boolean = true, tooFast: Boolean = false, mode: String = "typed") =
        SnapshotReview("r-$card-$at", card, Instant.parse(at), SyncState.QUEUED, 3, tooFast, mode, text)

    @Test
    fun fr05_redoPicksPlanCardsWithoutARealAnswerInPlanOrder() {
        val snapshot = SessionSnapshot(
            topics = emptyList(),
            lessons = emptyList(),
            cards = listOf("x1", "x2", "y1", "l1", "l2").map(::card),
            reviews = listOf(
                answer("x2", "2026-12-01T05:40:00Z", text = false),
                answer("x1", "2026-12-01T05:41:00Z"),
                answer("y1", "2026-12-01T05:42:00Z", tooFast = true),
                answer("l1", "2026-12-01T05:20:00Z"), // before the plan started
                answer("l2", "2026-12-01T05:43:00Z", text = false, mode = "choice"),
            ),
        )
        assertEquals(listOf("x2", "y1", "l1"), RedoPicker.pick(plan, snapshot, now, zone))
        // A card the store no longer holds is not picked.
        val without = snapshot.copy(cards = snapshot.cards.filter { it.id != "y1" })
        assertEquals(listOf("x2", "l1"), RedoPicker.pick(plan, without, now, zone))
        // Not today's plan: nothing to redo.
        assertEquals(emptyList(), RedoPicker.pick(plan, snapshot, Instant.parse("2026-12-01T22:00:00Z"), zone))
    }
}
