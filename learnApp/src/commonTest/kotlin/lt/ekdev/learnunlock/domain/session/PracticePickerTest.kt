package lt.ekdev.learnunlock.domain.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.domain.fsrs.CardState

/** FR-06: a practice round picks learned cards not yet answered today. */
class PracticePickerTest {

    private val zone = TimeZone.of("Europe/Vilnius")
    private val now = Instant.parse("2026-12-01T09:00:00Z")
    private val created = Instant.parse("2026-11-01T10:00:00Z")

    private val lessons = listOf(
        SnapshotLesson("A", "T", LessonStatus.ACTIVE, 0, created),
        SnapshotLesson("Z", "T", LessonStatus.ARCHIVED, 1, created),
    )

    private fun card(id: String, due: String, state: CardState = CardState.REVIEW, lesson: String = "A") =
        SnapshotCard(id, lesson, state, Instant.parse(due), created, "recall", "x", null)

    private fun review(card: String, at: String, state: SyncState) =
        SnapshotReview("r-$card", card, Instant.parse(at), state, 3, false, "typed", true)

    private val cards = listOf(
        card("p1", "2026-12-03T12:00:00Z"),
        card("p2", "2026-12-02T12:00:00Z"),
        card("p3", "2026-12-05T06:00:00Z"),
        card("p4", "2026-12-04T12:00:00Z"),
        card("p5", "2026-12-06T12:00:00Z"),
        card("p6", "2026-12-02T12:00:00Z"),
        card("p7", "2026-12-02T06:00:00Z"),
        card("p8", "2026-11-30T06:00:00Z", state = CardState.NEW),
        card("p9", "2026-11-30T06:00:00Z", lesson = "Z"),
        card("p10", "2026-12-05T12:00:00Z"),
    )
    private val reviews = listOf(
        review("p7", "2026-12-01T07:00:00Z", SyncState.QUEUED),
        review("p10", "2026-12-01T07:30:00Z", SyncState.REJECTED),
    )

    @Test
    fun fr06_aPracticeRoundPicksLearnedCardsNotYetAnsweredToday() {
        val snapshot = SessionSnapshot(emptyList(), lessons, cards, reviews)
        assertEquals(listOf("p2", "p6", "p1", "p4", "p3"), PracticePicker.pick(snapshot, now, zone, 5))
        assertEquals(listOf("p2", "p6", "p1", "p4", "p3", "p10", "p5"), PracticePicker.pick(snapshot, now, zone, 10))

        val leftovers = SessionSnapshot(emptyList(), lessons, cards.filter { it.id in setOf("p7", "p8", "p9") }, reviews)
        assertEquals(emptyList(), PracticePicker.pick(leftovers, now, zone, 5))
    }
}
