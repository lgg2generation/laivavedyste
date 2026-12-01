package lt.ekdev.learnunlock.domain.inbox

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.domain.markdown.visibleTarget
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.domain.session.SessionSnapshot
import lt.ekdev.learnunlock.text.Strings

/** What the inbox lets Edgar do with a draft (FR-11, FR-22). */
enum class InboxAction { APPROVE, ARCHIVE }

/** A card of a draft, shown as plain text; its FSRS fields are not kept (all new). */
data class InboxCard(
    val id: String,
    val type: String,
    val prompt: String,
    val answer: String?,
    val explanation: String?,
    val options: List<String>?,
)

/** The news item a draft came from (FR-13, FR-20); null for lessons added by hand and the digest. */
data class InboxIngest(val url: String, val relevance: Int?, val reason: String?)

/**
 * One `GET /inbox` entry (FR-22). [id] and every card id are checked canonical lowercase
 * UUIDs (see `toInboxEntry`), so [id] may be put into a request path. Every text field is
 * model-written or fetched data: shown, never obeyed (SEC-01).
 */
data class InboxEntry(
    val id: String,
    val topicId: String,
    val type: String,
    val title: String,
    val bodyMd: String?,
    val mediaUrl: String?,
    val sourceUrl: String?,
    val createdAt: Instant,
    val cards: List<InboxCard>,
    val ingest: InboxIngest?,
)

private val DIGEST_TITLE = Regex("Skipped in [0-9]{4}-W[0-9]{2}")

/** FR-21's weekly digest: no ingest, no cards, title exactly `Skipped in YYYY-Www` (ASCII digits). */
fun isWeeklyDigest(entry: InboxEntry): Boolean =
    entry.ingest == null && entry.cards.isEmpty() && DIGEST_TITLE.matches(entry.title)

/** A digest can only be archived (approving it would add a card-less lesson); others both. */
fun inboxActions(entry: InboxEntry): List<InboxAction> =
    if (isWeeklyDigest(entry)) listOf(InboxAction.ARCHIVE) else listOf(InboxAction.APPROVE, InboxAction.ARCHIVE)

/**
 * A list row's lines, in order: title, source, relevance (when known), reason (when not
 * blank) and the local date of `created_at` in [zone]. All plain text (SEC-01).
 */
fun inboxRowLines(entry: InboxEntry, zone: TimeZone): List<String> = buildList {
    add(safePlainText(entry.title))
    val ingest = entry.ingest
    add(
        when {
            ingest != null -> inboxSource(ingest.url)
            isWeeklyDigest(entry) -> Strings.inboxDigest
            else -> Strings.inboxAddedByHand
        },
    )
    ingest?.relevance?.let { add("${Strings.inboxRelevance} $it/10") }
    ingest?.reason?.takeIf { it.isNotBlank() }?.let { add(safePlainText(it)) }
    add(entry.createdAt.toLocalDateTime(zone).date.toString())
}

/** The lowercased host of an `http(s)` URL with a host, else the URL itself, both via `visibleTarget`. */
internal fun inboxSource(url: String): String {
    val rest = when {
        url.startsWith("https://", ignoreCase = true) -> url.substring(8)
        url.startsWith("http://", ignoreCase = true) -> url.substring(7)
        else -> return visibleTarget(url)
    }
    val authority = rest.takeWhile { it != '/' && it != '?' && it != '#' }.substringAfterLast('@')
    val host = if (authority.startsWith("[")) {
        authority.substringBefore(']') + "]".takeIf { ']' in authority }.orEmpty()
    } else {
        authority.substringBefore(':')
    }
    return if (host.isEmpty() || host == "[]") visibleTarget(url) else visibleTarget(host.lowercase())
}

/** Lessons waiting in the local store's inbox (as of the last full sync), for the home card. */
fun inboxCount(snapshot: SessionSnapshot): Int = snapshot.lessons.count { it.status == LessonStatus.INBOX }

/** The home card's label for [count] drafts waiting. */
fun inboxButtonLabel(count: Int): String = when {
    count <= 0 -> Strings.inboxEmpty
    count == 1 -> Strings.inboxWaitingOne
    else -> Strings.inboxWaitingMany.replace("%d", count.toString())
}
