package lt.ekdev.learnunlock.domain.session

import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.domain.fsrs.CardState

/** Where a review row stands with the backend. */
enum class SyncState(val wire: String) {
    /** Recorded on this device, not yet accepted by the backend. */
    QUEUED("queued"),

    /** The backend holds it (sent from here or pulled). */
    SYNCED("synced"),

    /** The backend refused it; it is never sent again. */
    REJECTED("rejected");

    companion object {
        /** @throws IllegalArgumentException for a name that is not a sync state. */
        fun fromWire(name: String): SyncState =
            entries.firstOrNull { it.wire == name }
                ?: throw IllegalArgumentException("unknown sync state '$name'")
    }
}

/** A lesson's status, stored and sent as its [wire] name. Only `active` lessons are learned. */
enum class LessonStatus(val wire: String) {
    INBOX("inbox"),
    ACTIVE("active"),
    ARCHIVED("archived");

    companion object {
        /** @throws IllegalArgumentException for a name that is not a lesson status. */
        fun fromWire(name: String): LessonStatus =
            entries.firstOrNull { it.wire == name }
                ?: throw IllegalArgumentException("unknown lesson status '$name'")
    }
}

/** Everything today's session depends on, read from the local store (FR-01). */
data class SessionSnapshot(
    val topics: List<SnapshotTopic>,
    val lessons: List<SnapshotLesson>,
    val cards: List<SnapshotCard>,
    val reviews: List<SnapshotReview>,
)

data class SnapshotTopic(val id: String, val position: Long)

data class SnapshotLesson(
    val id: String,
    val topicId: String,
    val status: LessonStatus,
    val position: Long,
    val createdAt: Instant,
)

/** A card as the session needs it; [optionsJson] is the backend's `options` list as JSON text. */
data class SnapshotCard(
    val id: String,
    val lessonId: String,
    val state: CardState,
    val due: Instant,
    val createdAt: Instant,
    val type: String,
    val answer: String?,
    val optionsJson: String?,
)

/**
 * A review row; [tooFast], [answerMode] and [hasAnswerText] (the answer text is not null
 * and not blank) are kept for the daily gate's counting (FR-07).
 */
data class SnapshotReview(
    val id: String,
    val cardId: String,
    val reviewedAt: Instant,
    val syncState: SyncState,
    val rating: Int,
    val tooFast: Boolean,
    val answerMode: String?,
    val hasAnswerText: Boolean = false,
)
