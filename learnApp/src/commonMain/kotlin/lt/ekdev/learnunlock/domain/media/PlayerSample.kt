package lt.ekdev.learnunlock.domain.media

import kotlin.math.roundToLong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** IFrame API player states, plus [PLAYER_NOT_READY] for "API not loaded yet". */
const val PLAYER_NOT_READY = -2
const val PLAYER_UNSTARTED = -1
const val PLAYER_ENDED = 0
const val PLAYER_PLAYING = 1
const val PLAYER_PAUSED = 2

private const val MAX_SECONDS = 86_400.0
private const val TIMEOUT_MS = 30_000L

/** One poll of `window.luSample()` (FR-16); times in ms, [durationMs] 0 = unknown. */
data class PlayerSample(
    val tMs: Long,
    val durationMs: Long,
    val state: Int,
    val error: Int?,
    /** The `v` parameter of the player's current video URL, when it has one. */
    val videoId: String?,
)

/** Why a video lesson cannot play; each has a line in `Strings`. */
enum class UnavailableReason { BAD_URL, BAD_CLIP, TOO_SMALL, TIMEOUT, OFFLINE, BAD_REQUEST, PLAYER_ERROR, NOT_FOUND, EMBED_BLOCKED, NOT_SUPPORTED }

/**
 * Decodes what `evaluateJavascript("window.luSample()")` hands back: the JSON encoding of
 * the string the page returns, which holds the sample object. Anything else is null:
 * not a string, not an object, `t`/`d` not numbers in 0..86 400 s, `s` not an integer in
 * −2..5, `e` not absent/null/integer, `u` not absent/null/string.
 */
fun parsePlayerSample(raw: String?): PlayerSample? {
    if (raw == null) return null
    val outer = parseJson(raw) as? JsonPrimitive ?: return null
    if (!outer.isString) return null
    val obj = parseJson(outer.content) as? JsonObject ?: return null
    val t = seconds(obj["t"]) ?: return null
    val d = seconds(obj["d"]) ?: return null
    val s = integer(obj["s"])?.takeIf { it in -2L..5L } ?: return null
    val e = when (val v = obj["e"]) {
        null, JsonNull -> null
        else -> integer(v)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE } ?: return null
    }
    val u = when (val v = obj["u"]) {
        null, JsonNull -> null
        is JsonPrimitive -> if (v.isString) v.content else return null
        else -> return null
    }
    return PlayerSample(
        tMs = (t * 1000).roundToLong(),
        durationMs = (d * 1000).roundToLong(),
        state = s.toInt(),
        error = e?.toInt(),
        videoId = u?.let { videoIdOfPlayerUrl(it) },
    )
}

private fun parseJson(text: String): JsonElement? = try {
    Json.parseToJsonElement(text)
} catch (e: Exception) {
    null
}

private fun seconds(element: JsonElement?): Double? {
    val p = element as? JsonPrimitive ?: return null
    if (p.isString || p is JsonNull) return null
    val v = p.content.toDoubleOrNull() ?: return null
    return v.takeIf { it.isFinite() && it in 0.0..MAX_SECONDS }
}

private fun integer(element: JsonElement?): Long? {
    val p = element as? JsonPrimitive ?: return null
    if (p.isString || p is JsonNull) return null
    return p.content.toLongOrNull()
}

/** The 11-character `v` query parameter of the player's video URL, or null. */
private fun videoIdOfPlayerUrl(url: String): String? {
    val query = url.substringBefore('#').substringAfter('?', "")
    return queryValues(query, "v").firstOrNull()?.takeIf { isVideoId(it) }
}

/** False when the sample is of another video than [clip]'s (an end-screen suggestion): ignore it and pause. */
fun sampleFits(sample: PlayerSample, clip: YouTubeClip): Boolean =
    sample.videoId == null || sample.videoId == clip.videoId

/** True when no ready sample (state ≥ −1) came within 30 s of the page load. */
fun playerTimedOut(loadedAtMs: Long, nowMs: Long, readySeen: Boolean): Boolean =
    !readySeen && nowMs - loadedAtMs >= TIMEOUT_MS

/** The IFrame API's `onError` code as a reason; null for no error. */
fun playerErrorReason(error: Int?): UnavailableReason? = when (error) {
    null -> null
    2 -> UnavailableReason.BAD_REQUEST
    5 -> UnavailableReason.PLAYER_ERROR
    100 -> UnavailableReason.NOT_FOUND
    101, 150 -> UnavailableReason.EMBED_BLOCKED
    else -> UnavailableReason.PLAYER_ERROR
}
