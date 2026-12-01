package lt.ekdev.learnunlock.domain.share

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import lt.ekdev.learnunlock.text.Strings

// Sharing a link to the app (FR-12, `add-share-intent` design §2). Plain Kotlin: the shared
// text comes from any app on the phone and is untrusted data; nothing here interprets it
// beyond finding one URL in it.

/** Longest URL taken from a share. */
const val MAX_SHARED_URL_LENGTH = 2048

/** Longest note sent with a share (the backend's limit, in UTF-16 units here). */
const val MAX_SHARE_NOTE_LENGTH = 500

/** Most shares waiting in the outbox. */
const val MAX_PENDING_SHARES = 50

/** Most shares accepted into the outbox per local day (bounds what any app can send through the share sheet). */
const val MAX_SHARES_PER_DAY = 30

private const val TRAILING_PUNCTUATION = ".,;:!?'*"

/**
 * The first valid `http(s)` URL in [text], unchanged (the backend canonicalises), or null.
 * One forward scan, linear in the text's length.
 */
fun extractSharedUrl(text: String?): String? {
    if (text == null) return null
    var i = 0
    val n = text.length
    while (i < n) {
        val schemeEnd = schemeEndAt(text, i)
        if (schemeEnd < 0 || (i > 0 && text[i - 1].isLetterOrDigit())) {
            i++
            continue
        }
        var end = i
        while (end < n && !endsCandidate(text[end])) end++
        val url = trimCandidate(text, i, end)
        if (isValidSharedUrl(url, schemeEnd - i)) return url
        i = maxOf(end, i + 1)
    }
    return null
}

/** Index after `http://` or `https://` (ASCII case-insensitive) starting at [i], or -1. */
private fun schemeEndAt(text: String, i: Int): Int = when {
    text.regionMatches(i, "https://", 0, 8, ignoreCase = true) -> i + 8
    text.regionMatches(i, "http://", 0, 7, ignoreCase = true) -> i + 7
    else -> -1
}

private fun endsCandidate(c: Char): Boolean =
    c.isWhitespace() || c.isISOControl() || c == '<' || c == '>' || c == '"'

/** Trailing punctuation, and closing brackets without a matching opening one, cut off. */
private fun trimCandidate(text: String, start: Int, endExclusive: Int): String {
    var openParen = 0
    var closeParen = 0
    var openSquare = 0
    var closeSquare = 0
    for (k in start until endExclusive) {
        when (text[k]) {
            '(' -> openParen++
            ')' -> closeParen++
            '[' -> openSquare++
            ']' -> closeSquare++
        }
    }
    var end = endExclusive
    while (end > start) {
        val c = text[end - 1]
        when {
            c in TRAILING_PUNCTUATION -> end--
            c == ')' && closeParen > openParen -> { closeParen--; end-- }
            c == ']' && closeSquare > openSquare -> { closeSquare--; end-- }
            else -> break
        }
    }
    return text.substring(start, end)
}

/**
 * Invisible format characters: Unicode category Cf (zero-width spaces and joiners, U+FEFF,
 * the soft hyphen U+00AD, U+2060, ...) and the bidirectional controls (also Cf, listed so
 * the rule does not depend on the platform's Unicode tables).
 */
private fun isInvisibleFormat(c: Char): Boolean =
    c.category == CharCategory.FORMAT ||
        c == '\u061C' || c == '\u200E' || c == '\u200F' || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

private fun isValidSharedUrl(url: String, schemeLength: Int): Boolean {
    if (url.length > MAX_SHARED_URL_LENGTH) return false
    if (url.any(::isInvisibleFormat)) return false
    var authorityEnd = schemeLength
    while (authorityEnd < url.length && url[authorityEnd] != '/' && url[authorityEnd] != '?' && url[authorityEnd] != '#') {
        authorityEnd++
    }
    val authority = url.substring(schemeLength, authorityEnd)
    if (authority.isEmpty() || '@' in authority) return false
    val host = if (authority.startsWith("[")) {
        authority.substringBefore(']', missingDelimiterValue = "").removePrefix("[")
    } else {
        authority.substringBefore(':')
    }
    return host.isNotEmpty()
}

/**
 * [subject] (the share's `EXTRA_SUBJECT`) as the ingest `note`: control characters and
 * invisible format characters (Cf, bidi controls) become spaces, whitespace runs one space, trimmed and cut to [MAX_SHARE_NOTE_LENGTH] without
 * splitting a surrogate pair. Null when blank or equal to [url].
 */
fun shareNote(subject: String?, url: String): String? {
    if (subject == null) return null
    val cleaned = buildString(minOf(subject.length, MAX_SHARE_NOTE_LENGTH * 4)) {
        var lastSpace = true // drops leading whitespace
        for (c in subject) {
            val ch = if (c.isISOControl() || isInvisibleFormat(c)) ' ' else c
            if (ch.isWhitespace()) {
                if (!lastSpace) append(' ')
                lastSpace = true
            } else {
                append(ch)
                lastSpace = false
            }
            if (length > MAX_SHARE_NOTE_LENGTH) break
        }
    }.trimEnd()
    var note = cleaned
    if (note.length > MAX_SHARE_NOTE_LENGTH) {
        var cut = MAX_SHARE_NOTE_LENGTH
        if (note[cut - 1].isHighSurrogate()) cut--
        note = note.substring(0, cut).trimEnd()
    }
    return note.takeIf { it.isNotEmpty() && it != url }
}

/** One share waiting to be sent. Holds the URL and note only: never a token or an error text. */
@Serializable
data class QueuedShare(val id: String, val url: String, val note: String? = null, val sharedAtMs: Long)

/** The outbox's content (meta `share_outbox`), in share order. */
@Serializable
data class ShareQueue(val items: List<QueuedShare> = emptyList()) {

    enum class Add { Added, Duplicate, Full }

    data class AddResult(val outcome: Add, val queue: ShareQueue)

    /** A URL already waiting is [Add.Duplicate] (checked first, even when full); then [Add.Full]; else [Add.Added]. */
    fun add(item: QueuedShare): AddResult = when {
        items.any { it.url == item.url } -> AddResult(Add.Duplicate, this)
        items.size >= MAX_PENDING_SHARES -> AddResult(Add.Full, this)
        else -> AddResult(Add.Added, ShareQueue(items + item))
    }

    fun without(id: String): ShareQueue = ShareQueue(items.filterNot { it.id == id })

    fun encode(): String = queueJson.encodeToString(serializer(), this)

    companion object {
        private val queueJson = Json { ignoreUnknownKeys = true }

        /** The stored value, or an empty queue when there is none or it cannot be read. */
        fun decode(value: String?): ShareQueue {
            if (value == null) return ShareQueue()
            val decoded = try {
                queueJson.decodeFromString(serializer(), value)
            } catch (e: Exception) {
                return ShareQueue()
            }
            // Keep the invariants even for a value written by an older or damaged build.
            return ShareQueue(decoded.items.distinctBy { it.url }.take(MAX_PENDING_SHARES))
        }
    }
}

/** Why a share is waiting instead of sent. */
enum class SaveReason { NOT_CONFIGURED, UNAUTHORIZED, OFFLINE }

/** What became of one share. Carries no text from the backend and no token. */
sealed interface ShareResult {
    /** Queued by the backend (201). */
    data object Sent : ShareResult

    /** The backend already had that link (200, `created: false`). */
    data object AlreadyQueued : ShareResult

    /** Waiting in the outbox. */
    data class Saved(val reason: SaveReason) : ShareResult

    /** The backend refused it (a 4xx other than 401/408/429); dropped and counted. */
    data object Rejected : ShareResult

    /** No valid web link in the shared text; nothing stored. */
    data object NoLink : ShareResult

    /** Still 50 waiting after a send attempt; not stored. */
    data object Full : ShareResult

    /** Already [MAX_SHARES_PER_DAY] shares accepted today (local date); not stored. */
    data object DailyLimit : ShareResult
}

/** The short message shown after a share (NFR-04). */
fun shareToast(result: ShareResult): String = when (result) {
    ShareResult.Sent -> Strings.shareSent
    ShareResult.AlreadyQueued -> Strings.shareAlreadyQueued
    is ShareResult.Saved -> when (result.reason) {
        SaveReason.OFFLINE -> Strings.shareSavedOffline
        SaveReason.NOT_CONFIGURED -> Strings.shareSavedNoSettings
        SaveReason.UNAUTHORIZED -> Strings.shareSavedUnauthorized
    }
    ShareResult.Rejected -> Strings.shareRejected
    ShareResult.NoLink -> Strings.shareNoLink
    ShareResult.Full -> Strings.shareQueueFull
    ShareResult.DailyLimit -> Strings.shareDailyLimit
}

/** The sync card's share lines: waiting and refused counts, each only when not zero. */
fun shareStatusLines(pending: Int, rejected: Int): List<String> = buildList {
    if (pending > 0) add("${Strings.sharePending} $pending")
    if (rejected > 0) add("${Strings.shareRejectedCount} $rejected")
}
