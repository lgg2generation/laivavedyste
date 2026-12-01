package lt.ekdev.learnunlock.domain.inbox

import kotlinx.datetime.Instant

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
