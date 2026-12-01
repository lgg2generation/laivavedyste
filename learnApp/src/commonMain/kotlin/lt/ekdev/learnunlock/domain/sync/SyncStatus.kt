package lt.ekdev.learnunlock.domain.sync

import kotlinx.datetime.Instant

/** Why the last sync stopped; stored by its [wire] name. Never carries exception text. */
enum class SyncErrorKind(val wire: String) {
    OFFLINE("offline"),
    UNAUTHORIZED("unauthorized"),
    SERVER_ERROR("server_error"),
    CURSOR_STUCK("cursor_stuck"),
    BAD_RESPONSE("bad_response");

    companion object {
        fun fromWire(name: String?): SyncErrorKind? = entries.firstOrNull { it.wire == name }
    }
}

/** What the home screen shows about syncing (FR-19). Holds counts and kinds only, no token. */
data class SyncStatus(
    val configured: Boolean = false,
    val running: Boolean = false,
    val lastSyncAt: Instant? = null,
    val lastError: SyncErrorKind? = null,
    val queued: Int = 0,
    val rejected: Int = 0,
    /** Reviews due today by the session built on the phone. */
    val phoneReviewsDue: Int = 0,
    /** Title of today's new lesson on the phone, or null. */
    val phoneNewLesson: String? = null,
    /** `reviews_due_total` from the last pulled `GET /session/today`, or null before any pull. */
    val serverReviewsDue: Int? = null,
)
