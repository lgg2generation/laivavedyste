package lt.ekdev.learnunlock.data.remote

import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable
import lt.ekdev.learnunlock.domain.inbox.InboxCard
import lt.ekdev.learnunlock.domain.inbox.InboxEntry
import lt.ekdev.learnunlock.domain.inbox.InboxIngest

// Wire shapes of `GET /inbox` (FR-11, FR-22). Unknown keys are ignored (LearnJson).

@Serializable
data class InboxIngestDto(
    val url: String,
    val relevance: Int? = null,
    val reason: String? = null,
)

@Serializable
data class InboxEntryDto(
    val lesson: LessonOutDto,
    val cards: List<CardOutDto>,
    val ingest: InboxIngestDto? = null,
)

private val CANONICAL_UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

/** Whether [id] is a lowercase canonical UUID (`8-4-4-4-12` hex digits), safe as a path segment. */
fun isCanonicalUuid(id: String): Boolean = CANONICAL_UUID.matches(id)

/**
 * The entry in the app's types. Throws [IllegalArgumentException] when a lesson or card id
 * is not a canonical lowercase UUID or `created_at` cannot be parsed; [LearnApi] then turns
 * the whole answer into [ApiOutcome.BadResponse], so no other server text becomes a path.
 */
fun InboxEntryDto.toInboxEntry(): InboxEntry {
    require(isCanonicalUuid(lesson.id)) { "lesson id is not a canonical UUID" }
    for (card in cards) require(isCanonicalUuid(card.id)) { "card id is not a canonical UUID" }
    require(cards.map { it.id }.toSet().size == cards.size) { "duplicate card id" }
    val created = try {
        Instant.parse(lesson.createdAt)
    } catch (e: Exception) {
        throw IllegalArgumentException("created_at cannot be parsed")
    }
    return InboxEntry(
        id = lesson.id,
        topicId = lesson.topicId,
        type = lesson.type,
        title = lesson.title,
        bodyMd = lesson.bodyMd,
        mediaUrl = lesson.mediaUrl,
        sourceUrl = lesson.sourceUrl,
        createdAt = created,
        cards = cards.map { InboxCard(it.id, it.type, it.prompt, it.answer, it.explanation, it.options) },
        ingest = ingest?.let { InboxIngest(it.url, it.relevance, it.reason) },
    )
}

/**
 * The whole `GET /inbox` answer. Besides [toInboxEntry]'s checks, a lesson id listed twice
 * throws [IllegalArgumentException] (the list's keys must be unique), so the answer becomes
 * [ApiOutcome.BadResponse].
 */
fun List<InboxEntryDto>.toInboxEntries(): List<InboxEntry> {
    val entries = map { it.toInboxEntry() }
    require(entries.map { it.id }.toSet().size == entries.size) { "duplicate lesson id" }
    return entries
}
