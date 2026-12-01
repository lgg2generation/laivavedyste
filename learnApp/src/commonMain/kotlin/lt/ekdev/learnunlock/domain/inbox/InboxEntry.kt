package lt.ekdev.learnunlock.domain.inbox

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.domain.markdown.visibleTarget
import lt.ekdev.learnunlock.domain.markdown.webHost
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
 * A list row's lines (FR-22): [title], [source], [relevance] (when known and within
 * 0..10), [reason] (when not blank) and the local [date] of `created_at`. All plain text
 * (SEC-01). [all] is the lines in the order they are shown.
 */
data class InboxRowLines(
    val title: String,
    val source: String,
    val relevance: String?,
    val reason: String?,
    val date: String,
) {
    val all: List<String> get() = listOfNotNull(title, source, relevance, reason, date)
}

fun inboxRowLines(entry: InboxEntry, zone: TimeZone): InboxRowLines {
    val ingest = entry.ingest
    return InboxRowLines(
        title = safePlainText(entry.title),
        source = when {
            ingest != null -> inboxSource(ingest.url)
            isWeeklyDigest(entry) -> Strings.inboxDigest
            else -> Strings.inboxAddedByHand
        },
        relevance = ingest?.relevance?.takeIf { it in 0..10 }?.let { "${Strings.inboxRelevance} $it/10" },
        reason = ingest?.reason?.takeIf { it.isNotBlank() }?.let { safePlainText(it) },
        date = entry.createdAt.toLocalDateTime(zone).date.toString(),
    )
}

/**
 * The host of [url] when it is a link that opens ([webHost], the same rule as
 * `isOpenableLink`), else the URL itself through `visibleTarget`, so a shown host is never
 * one the link would not open (user info, backslashes and non-ASCII hosts show the URL).
 */
internal fun inboxSource(url: String): String = webHost(url) ?: visibleTarget(url)

/** Lessons waiting in the local store's inbox (as of the last full sync), for the home card. */
fun inboxCount(snapshot: SessionSnapshot): Int = snapshot.lessons.count { it.status == LessonStatus.INBOX }

/** The home card's label for [count] drafts waiting. */
fun inboxButtonLabel(count: Int): String = when {
    count <= 0 -> Strings.inboxEmpty
    count == 1 -> Strings.inboxWaitingOne
    else -> Strings.inboxWaitingMany.replace("%d", count.toString())
}
