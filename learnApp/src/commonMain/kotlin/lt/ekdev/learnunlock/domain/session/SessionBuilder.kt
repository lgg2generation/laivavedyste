package lt.ekdev.learnunlock.domain.session

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.domain.fsrs.CardState

/** Today's new lesson and the cards to show for it. */
data class NewLesson(val lessonId: String, val cardIds: List<String>)

/** Today's session, as `GET /session/today` returns it (FR-01). */
data class Session(
    val date: LocalDate,
    val dayStart: Instant,
    val dayEnd: Instant,
    /** Card ids, ordered by due then id. */
    val reviews: List<String>,
    val reviewsDueTotal: Int,
    val reviewsDoneToday: Int,
    val newLesson: NewLesson?,
)

/**
 * Builds today's session on the phone by the backend's rule (FR-01, change
 * `add-daily-session` `design.md` §2–§3, change `add-explain-grading` `design.md` §11),
 * from the local store's [SessionSnapshot]. A lesson is new only while none of its cards
 * has a review before the day starts; once one has, the lesson is learned and its cards
 * still in state new (an explain card added later) join the due reviews.
 * Rejected review rows never reached the backend and are not counted; reviews of
 * cards the snapshot does not hold are ignored. Id ties follow lowercase UUID string
 * order, which equals Postgres `uuid` order.
 */
object SessionBuilder {

    fun build(snapshot: SessionSnapshot, now: Instant, zone: TimeZone, maxReviews: Int): Session {
        val date = now.toLocalDateTime(zone).date
        val dayStart = date.atStartOfDayIn(zone)
        val dayEnd = date.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone)

        val cardsById = snapshot.cards.associateBy { it.id }
        val counted = snapshot.reviews.filter { it.syncState != SyncState.REJECTED && it.cardId in cardsById }
        val everReviewed = counted.mapTo(HashSet()) { it.cardId }
        val learnedLessons = counted
            .filter { it.reviewedAt < dayStart }
            .mapTo(HashSet()) { cardsById.getValue(it.cardId).lessonId }
        val cardsByLesson = snapshot.cards.groupBy { it.lessonId }
        val topicPosition = snapshot.topics.associate { it.id to it.position }
        val activeLessonIds = snapshot.lessons.filter { it.status == LessonStatus.ACTIVE }.mapTo(HashSet()) { it.id }

        // First active lesson with cards, none of them reviewed before the day started.
        val lesson = snapshot.lessons
            .filter { it.status == LessonStatus.ACTIVE && it.topicId in topicPosition }
            .filter { l -> l.id !in learnedLessons && cardsByLesson[l.id].orEmpty().isNotEmpty() }
            .minWithOrNull(
                compareBy<SnapshotLesson>({ topicPosition.getValue(it.topicId) }, { it.position })
                    .thenBy { it.createdAt }
                    .thenBy { it.id },
            )
        val newLesson = lesson?.let { l ->
            NewLesson(
                lessonId = l.id,
                cardIds = cardsByLesson[l.id].orEmpty()
                    .filter { it.id !in everReviewed || it.due < dayEnd }
                    .sortedWith(compareBy<SnapshotCard>({ it.createdAt }, { it.id }))
                    .take(MAX_UNCAPPED_ROWS)
                    .map { it.id },
            )
        }
        val excludedLesson = lesson?.id

        val reviewedToday = counted
            .filter { it.reviewedAt >= dayStart && it.reviewedAt < dayEnd }
            .filter { cardsById.getValue(it.cardId).lessonId != excludedLesson }
            .mapTo(HashSet()) { it.cardId }
        val dueOrder = compareBy<SnapshotCard>({ it.due }, { it.id })
        val due = snapshot.cards
            .filter {
                it.lessonId in activeLessonIds &&
                    it.lessonId != excludedLesson &&
                    (it.state != CardState.NEW || it.lessonId in learnedLessons) &&
                    it.due < dayEnd
            }
            .sortedWith(dueOrder)
        val doneToday = reviewedToday.size
        // Cards reviewed today and due again take no slot; the limit applies to the rest.
        val again = due.filter { it.id in reviewedToday }.take(MAX_UNCAPPED_ROWS)
        val fresh = due.filter { it.id !in reviewedToday }.take(maxOf(0, maxReviews - doneToday))

        return Session(
            date = date,
            dayStart = dayStart,
            dayEnd = dayEnd,
            reviews = (again + fresh).sortedWith(dueOrder).map { it.id },
            reviewsDueTotal = due.size,
            reviewsDoneToday = doneToday,
            newLesson = newLesson,
        )
    }

    /**
     * Guard on the groups without a slot limit (again-today cards, the new lesson's
     * cards), as the backend's `sessions.MAX_UNCAPPED_ROWS`.
     */
    const val MAX_UNCAPPED_ROWS = 500
}
