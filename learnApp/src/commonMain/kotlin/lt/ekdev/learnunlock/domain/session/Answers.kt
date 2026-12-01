package lt.ekdev.learnunlock.domain.session

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import lt.ekdev.learnunlock.text.Strings

const val CARD_TYPE_MULTIPLE_CHOICE = "multiple_choice"
const val CARD_TYPE_EXPLAIN_BACK = "explain_back"

/**
 * The options of a valid multiple-choice card, in stored order: [type] is
 * `multiple_choice` and [optionsJson] is a JSON array of at least two distinct strings
 * that contains [answer]. Null otherwise; such a card is shown as a recall card. The one
 * check used for both ordering and display (FR-18).
 */
fun choiceOptions(type: String, optionsJson: String?, answer: String?): List<String>? {
    if (type != CARD_TYPE_MULTIPLE_CHOICE || optionsJson == null || answer == null) return null
    val array = try {
        Json.parseToJsonElement(optionsJson) as? JsonArray
    } catch (e: IllegalArgumentException) { // SerializationException is one
        null
    } ?: return null
    val options = array.map { element ->
        val primitive = element as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        primitive.content
    }
    if (options.size < 2 || options.toSet().size != options.size || answer !in options) return null
    return options
}

/** Longest answer text sent to the backend (its `MAX_CARD_TEXT`). */
const val MAX_ANSWER_TEXT = 20_000

/** Longest `duration_ms` the backend accepts (one day). */
const val MAX_DURATION_MS = 86_400_000L

/**
 * A typed answer made safe to store and send: NUL characters removed (the backend refuses
 * them), trimmed, at most [MAX_ANSWER_TEXT] characters (never ending in half a surrogate
 * pair); null when blank. The text is data, never interpreted (SEC-01).
 */
fun sanitizeAnswerText(text: String): String? {
    var t = text.replace("\u0000", "").trim()
    if (t.length > MAX_ANSWER_TEXT) {
        t = t.substring(0, MAX_ANSWER_TEXT)
        if (t.last().isHighSurrogate()) t = t.dropLast(1)
    }
    return t.ifBlank { null }
}

/** [ms] clamped to what the backend accepts. */
fun clampDurationMs(ms: Long): Long = ms.coerceIn(0L, MAX_DURATION_MS)

/** 32-bit FNV-1a of [text]'s UTF-8 bytes (offset basis 0x811c9dc5, prime 0x01000193). */
fun fnv1a32(text: String): UInt {
    var hash = 0x811c9dc5u
    for (byte in text.encodeToByteArray()) {
        hash = (hash xor (byte.toUInt() and 0xffu)) * 0x01000193u
    }
    return hash
}

/**
 * [options] in display order for card [cardId] on plan date [date]: sorted by
 * `fnv1a32("$cardId|$date|$option")` (unsigned), ties by stored order. Stable across a
 * resume the same day, the same on every platform (FR-18).
 */
fun optionOrder(cardId: String, options: List<String>, date: String): List<String> =
    options.withIndex()
        .sortedWith(compareBy<IndexedValue<String>>({ fnv1a32("$cardId|$date|${it.value}") }, { it.index }))
        .map { it.value }

/** Multiple choice: the card's answer is Good (3), any other option Again (1). */
fun choiceRating(picked: String, answer: String?): Int = if (picked == answer) 3 else 1

/** The home card's view of today's session. */
sealed interface SessionSummary {
    /** Not read from the store yet. */
    data object Unknown : SessionSummary

    /** No plan for today: what opening the session would start with. */
    data class NotStarted(val reviews: Int, val lessonTitle: String?) : SessionSummary
    data class InProgress(val settled: Int, val total: Int) : SessionSummary
    data class Done(val nothingToLearn: Boolean) : SessionSummary
}

/** Lines for the home card; numbers are appended outside the [Strings] constants (NFR-04). */
fun sessionSummaryLines(summary: SessionSummary): List<String> = when (summary) {
    SessionSummary.Unknown -> emptyList()
    is SessionSummary.NotStarted -> listOf(
        Strings.sessionSummaryNotStarted + " " + summary.reviews,
        Strings.syncNewLesson + " " + (summary.lessonTitle ?: Strings.syncNoNewLesson),
    )
    is SessionSummary.InProgress -> listOf(Strings.sessionSummaryInProgress + " " + summary.settled + " / " + summary.total)
    is SessionSummary.Done ->
        if (summary.nothingToLearn) listOf(Strings.sessionSummaryDone, Strings.sessionNothingToLearn) else listOf(Strings.sessionSummaryDone)
}

/** The home card's button: start (no plan yet), continue, or review a finished session. */
fun sessionButtonLabel(summary: SessionSummary): String = when (summary) {
    SessionSummary.Unknown, is SessionSummary.NotStarted -> Strings.sessionStart
    is SessionSummary.InProgress -> Strings.sessionContinue
    is SessionSummary.Done -> Strings.sessionReview
}

/**
 * [heard] (a final speech result) appended to the explain card's [current] text (FR-15):
 * both trimmed, one space between; a blank [heard] changes nothing.
 */
fun appendHeard(current: String, heard: String): String {
    val h = heard.trim()
    if (h.isEmpty()) return current
    val c = current.trim()
    return if (c.isEmpty()) h else "$c $h"
}
