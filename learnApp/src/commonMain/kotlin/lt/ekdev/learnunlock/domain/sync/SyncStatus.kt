package lt.ekdev.learnunlock.domain.sync

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.text.Strings

/** Why the last sync stopped; stored by its [wire] name. Never carries exception text. */
enum class SyncErrorKind(val wire: String) {
    OFFLINE("offline"),
    UNAUTHORIZED("unauthorized"),
    SERVER_ERROR("server_error"),
    CURSOR_STUCK("cursor_stuck"),
    BAD_RESPONSE("bad_response"),

    /** The phone's own store or credential storage failed. */
    LOCAL_ERROR("local_error");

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

/**
 * The home screen's sync card as text lines (FR-19, design §6). Labels come from
 * [Strings]; numbers and times are appended here, outside the constants. [zone] formats
 * the last sync time. Holds no token: [SyncStatus] has none.
 */
fun syncStatusLines(status: SyncStatus, zone: TimeZone): List<String> = buildList {
    if (!status.configured) {
        add(Strings.syncNotConfigured)
    } else if (status.lastSyncAt == null) {
        add(Strings.syncNever)
    } else {
        add("${Strings.syncLastSync} ${formatLocal(status.lastSyncAt, zone)}")
    }
    if (status.running) add(Strings.syncRunning)
    add("${Strings.syncQueued} ${status.queued}")
    if (status.rejected > 0) add("${Strings.syncRejected} ${status.rejected}")
    when (status.lastError) {
        SyncErrorKind.OFFLINE -> add(Strings.syncErrorOffline)
        SyncErrorKind.UNAUTHORIZED -> add(Strings.syncErrorUnauthorized)
        SyncErrorKind.SERVER_ERROR -> add(Strings.syncErrorServer)
        SyncErrorKind.CURSOR_STUCK -> add(Strings.syncErrorCursorStuck)
        SyncErrorKind.BAD_RESPONSE -> add(Strings.syncErrorBadResponse)
        SyncErrorKind.LOCAL_ERROR -> add(Strings.syncErrorLocal)
        null -> Unit
    }
    add("${Strings.syncOnPhone} ${status.phoneReviewsDue}")
    add("${Strings.syncNewLesson} ${status.phoneNewLesson ?: Strings.syncNoNewLesson}")
    status.serverReviewsDue?.let { add("${Strings.syncServer} $it") }
}

private fun formatLocal(at: Instant, zone: TimeZone): String {
    val t = at.toLocalDateTime(zone)
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${t.year}-${two(t.monthNumber)}-${two(t.dayOfMonth)} ${two(t.hour)}:${two(t.minute)}"
}
