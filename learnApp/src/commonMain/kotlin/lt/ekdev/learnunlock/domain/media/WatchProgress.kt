package lt.ekdev.learnunlock.domain.media

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Most watched spans kept; beyond it the two neighbours with the smallest gap are joined. */
const val MAX_WATCHED_SPANS = 500

/** Longest step between two playing samples that counts as normal playback (1 s polls at up to 2x). */
private const val MAX_STEP_MS = 3_000L

/** Watched positions [startMs, endMs) of the video, in ms. */
data class WatchedSpan(val startMs: Long, val endMs: Long)

/** The clip window in ms of the video. */
data class ClipWindow(val startMs: Long, val endMs: Long) {
    val lengthMs: Long get() = endMs - startMs
}

/**
 * Where [clip] plays (FR-16): from its start to its end capped at the duration when that is
 * known, to its end while the duration is unknown, or to the duration when the clip has no
 * end. Null when there is neither an end nor a known duration. A window whose end is not
 * after its start is returned as is (the video is then unavailable, [VideoWatch.onSample]).
 */
fun clipWindowMs(clip: YouTubeClip, durationMs: Long?): ClipWindow? {
    val start = clip.startS * 1000L
    val known = durationMs?.takeIf { it > 0 }
    val clipEnd = clip.endS?.let { it * 1000L }
    val end = when {
        clipEnd != null && known != null -> minOf(clipEnd, known)
        clipEnd != null -> clipEnd
        known != null -> known
        else -> return null
    }
    return ClipWindow(start, end)
}

/**
 * The distinct positions of a clip covered by normal playback (FR-16): a step counts when
 * two consecutive samples are both playing and 1..3000 ms apart; seeks, backward steps and
 * non-playing samples add nothing. [spans] are sorted, merged and at most
 * [MAX_WATCHED_SPANS]; [lastPlayingMs] is transient (not encoded).
 */
data class WatchProgress(
    val spans: List<WatchedSpan> = emptyList(),
    val lastPlayingMs: Long? = null,
) {
    /** Folds one sample that fits [clip] ([sampleFits]); [durationMs] is the known duration or null. */
    fun fold(sample: PlayerSample, clip: YouTubeClip, durationMs: Long?): WatchProgress {
        if (!sampleFits(sample, clip)) return this
        if (sample.state != PLAYER_PLAYING) return copy(lastPlayingMs = null)
        val last = lastPlayingMs
        val t = sample.tMs
        var next = spans
        if (last != null && t - last in 1..MAX_STEP_MS) {
            val window = clipWindowMs(clip, durationMs)
            val lo = maxOf(last, clip.startS * 1000L)
            val hi = minOf(t, window?.endMs ?: Long.MAX_VALUE)
            if (hi > lo) next = merge(spans + WatchedSpan(lo, hi))
        }
        return WatchProgress(next, t)
    }

    /** Total watched ms. */
    fun watchedMs(): Long = spans.sumOf { it.endMs - it.startMs }

    /** Watched ms inside [window]. */
    fun watchedMsIn(window: ClipWindow): Long =
        spans.sumOf { maxOf(0L, minOf(it.endMs, window.endMs) - maxOf(it.startMs, window.startMs)) }

    /** Watched when watched time × 5 ≥ window length × 4 (integer math). */
    fun isDone(clip: YouTubeClip, durationMs: Long?): Boolean {
        val window = clipWindowMs(clip, durationMs) ?: return false
        if (window.lengthMs <= 0) return false
        return watchedMsIn(window) * 5 >= window.lengthMs * 4
    }

    /** `{"intervals":[[a,b],...]}`, as stored under meta `video_watch:<lessonId>`. */
    fun encode(): String = spans.joinToString(",", "{\"intervals\":[", "]}") { "[${it.startMs},${it.endMs}]" }

    companion object {
        /** Meta key of a lesson's watched spans. */
        fun metaKey(lessonId: String): String = "video_watch:$lessonId"

        /** The stored value, or null for anything that is not a valid encoding (read as nothing watched). */
        fun decode(text: String?): WatchProgress? {
            if (text == null) return null
            val root = try {
                Json.parseToJsonElement(text)
            } catch (e: Exception) {
                return null
            } as? JsonObject ?: return null
            val list = root["intervals"] as? JsonArray ?: return null
            if (list.size > MAX_WATCHED_SPANS) return null
            val spans = list.map { item ->
                val pair = item as? JsonArray ?: return null
                if (pair.size != 2) return null
                val a = longOf(pair[0]) ?: return null
                val b = longOf(pair[1]) ?: return null
                if (a < 0 || b <= a) return null
                WatchedSpan(a, b)
            }
            return WatchProgress(merge(spans))
        }

        private fun longOf(e: kotlinx.serialization.json.JsonElement): Long? {
            val p = e as? JsonPrimitive ?: return null
            if (p.isString) return null
            return p.content.toLongOrNull()
        }

        internal fun merge(input: List<WatchedSpan>): List<WatchedSpan> {
            val sorted = input.sortedBy { it.startMs }
            val out = ArrayList<WatchedSpan>(sorted.size)
            for (s in sorted) {
                val last = out.lastOrNull()
                if (last != null && s.startMs <= last.endMs) {
                    out[out.size - 1] = WatchedSpan(last.startMs, maxOf(last.endMs, s.endMs))
                } else {
                    out += s
                }
            }
            while (out.size > MAX_WATCHED_SPANS) {
                var best = 0
                for (i in 1 until out.size - 1) {
                    if (out[i + 1].startMs - out[i].endMs < out[best + 1].startMs - out[best].endMs) best = i
                }
                out[best] = WatchedSpan(out[best].startMs, out[best + 1].endMs)
                out.removeAt(best + 1)
            }
            return out
        }
    }
}

/**
 * A video lesson's watch state (FR-16): the clip (null when `media_url` is not an accepted
 * YouTube URL), the watched spans, the last known duration and why it cannot play.
 */
data class VideoWatch(
    val clip: YouTubeClip?,
    val progress: WatchProgress = WatchProgress(),
    val durationMs: Long? = null,
    val unavailable: UnavailableReason? = if (clip == null) UnavailableReason.BAD_URL else null,
) {
    val isDone: Boolean get() = clip != null && progress.isDone(clip, durationMs)

    /** Percent of the clip window watched (0 while the window is unknown), at most 100. */
    val watchedPercent: Int
        get() {
            val window = clip?.let { clipWindowMs(it, durationMs) } ?: return 0
            if (window.lengthMs <= 0) return 0
            return (progress.watchedMsIn(window) * 100 / window.lengthMs).coerceIn(0, 100).toInt()
        }

    /**
     * Folds a parsed sample: a foreign video changes nothing; an error makes the video
     * unavailable; a non-zero duration replaces the known one (0 never does); a window whose
     * end is not after its start makes it unavailable ([UnavailableReason.BAD_CLIP]).
     */
    fun onSample(sample: PlayerSample): VideoWatch {
        val c = clip ?: return this
        if (unavailable != null || !sampleFits(sample, c)) return this
        playerErrorReason(sample.error)?.let { return copy(unavailable = it) }
        val known = if (sample.durationMs > 0) sample.durationMs else durationMs
        val window = clipWindowMs(c, known)
        if (window != null && window.endMs <= window.startMs) return copy(durationMs = known, unavailable = UnavailableReason.BAD_CLIP)
        return copy(progress = progress.fold(sample, c, known), durationMs = known)
    }
}
