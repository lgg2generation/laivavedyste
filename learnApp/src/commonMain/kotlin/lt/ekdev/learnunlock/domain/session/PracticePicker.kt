package lt.ekdev.learnunlock.domain.session

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.domain.fsrs.CardState

/** The cards of a practice round, which earns top-ups after the daily gate (FR-06). */
object PracticePicker {

    /**
     * Up to [size] cards of active lessons that are not `new` (a new card needs its lesson
     * first) and have no queued or synced answer on [now]'s local date; by due time, then id.
     */
    fun pick(snapshot: SessionSnapshot, now: Instant, zone: TimeZone, size: Int): List<String> {
        val today = now.toLocalDateTime(zone).date
        val active = snapshot.lessons.filter { it.status == LessonStatus.ACTIVE }.mapTo(HashSet()) { it.id }
        val answeredToday = snapshot.reviews
            .filter { it.syncState != SyncState.REJECTED && it.reviewedAt.toLocalDateTime(zone).date == today }
            .mapTo(HashSet()) { it.cardId }
        return snapshot.cards
            .filter { it.lessonId in active && it.state != CardState.NEW && it.id !in answeredToday }
            .sortedWith(compareBy<SnapshotCard>({ it.due }, { it.id }))
            .take(size.coerceAtLeast(0))
            .map { it.id }
    }
}
