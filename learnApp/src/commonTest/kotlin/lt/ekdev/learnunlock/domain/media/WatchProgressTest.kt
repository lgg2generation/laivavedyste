package lt.ekdev.learnunlock.domain.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** FR-16: watched time is distinct positions inside the clip window; done at 80 %. */
class WatchProgressTest {

    private val clip = YouTubeClip("zjkBMFhNj_g", 60, 300)
    private val duration = 600_000L

    private fun sample(s: Int, state: Int = PLAYER_PLAYING, d: Int = 600, error: Int? = null) =
        PlayerSample(tMs = s * 1000L, durationMs = d * 1000L, state = state, error = error, videoId = null)

    private fun WatchProgress.play(seconds: Iterable<Int>, c: YouTubeClip = clip, d: Long? = duration): WatchProgress =
        seconds.fold(this) { p, s -> p.fold(sample(s), c, d) }

    @Test
    fun fr16_eightyPercentOnce() {
        val at251 = WatchProgress().play(60..251)
        assertEquals(191_000, at251.watchedMs())
        assertFalse(at251.isDone(clip, duration))
        val at252 = at251.play(listOf(252))
        assertEquals(192_000, at252.watchedMs())
        assertTrue(at252.isDone(clip, duration))

        // (a) a seek counts nothing
        assertEquals(4_000, WatchProgress().play(listOf(60, 61, 62, 250, 251, 252)).watchedMs())
        // (b) watching twice counts once
        assertEquals(60_000, WatchProgress().play(60..120).play(60..120).watchedMs())
        // (c) a pause breaks the step
        val c = WatchProgress().play(listOf(60, 61)).fold(sample(62, state = 2), clip, duration).play(listOf(63, 64))
        assertEquals(2_000, c.watchedMs())
        // (d) only inside the clip
        assertEquals(10_000, WatchProgress().play(290..310).watchedMs())
    }

    @Test
    fun fr16_stepsLongerThan3sOrBackwardsCountNothing() {
        val p = WatchProgress().play(listOf(60, 63, 67, 66))
        assertEquals(3_000, p.watchedMs())
        assertEquals(66_000, p.lastPlayingMs)
        assertNull(p.fold(sample(70, state = 3), clip, duration).lastPlayingMs)
    }

    @Test
    fun fr16_clipWindowFollowsTheVideo() {
        val open = YouTubeClip("zjkBMFhNj_g", 0, null)
        var media = VideoWatch(open)
        media = media.onSample(sample(0, d = 0))
        assertNull(clipWindowMs(open, media.durationMs))
        assertFalse(media.isDone)
        for (s in 0..80) media = media.onSample(sample(s, d = 100))
        assertEquals(ClipWindow(0, 100_000), clipWindowMs(open, media.durationMs))
        assertTrue(media.isDone)
        media = media.onSample(sample(81, d = 0))
        assertEquals(100_000L, media.durationMs)

        val unknown = VideoWatch(clip).onSample(sample(60, d = 0))
        assertEquals(ClipWindow(60_000, 300_000), clipWindowMs(clip, unknown.durationMs))
        assertNull(unknown.unavailable)

        val short = VideoWatch(clip).onSample(sample(10, d = 50))
        assertEquals(UnavailableReason.BAD_CLIP, short.unavailable)
    }

    @Test
    fun fr16_sampleErrorAndForeignVideo() {
        val failed = VideoWatch(clip).onSample(sample(0, state = -1, d = 0, error = 150))
        assertEquals(UnavailableReason.EMBED_BLOCKED, failed.unavailable)
        val foreign = PlayerSample(61_000, 600_000, PLAYER_PLAYING, null, "aaaaaaaaaaa")
        val before = VideoWatch(clip).onSample(sample(60))
        assertEquals(before, before.onSample(foreign))
    }

    @Test
    fun fr16_encodeDecode() {
        val p = WatchProgress().play(60..150)
        val decoded = WatchProgress.decode(p.encode())
        assertEquals(listOf(WatchedSpan(60_000, 150_000)), decoded?.spans)
        assertEquals("{\"intervals\":[[60000,150000]]}", p.encode())
        for (bad in listOf(null, "garbage", "{}", "{\"intervals\":[[5,1]]}", "{\"intervals\":[[-1,5]]}", "{\"intervals\":[[1]]}")) {
            assertNull(WatchProgress.decode(bad), bad)
        }
        val tooMany = (0 until 501).joinToString(",", "{\"intervals\":[", "]}") { "[${it * 10},${it * 10 + 5}]" }
        assertNull(WatchProgress.decode(tooMany))
    }

    @Test
    fun fr16_atMost500SpansJoiningSmallestGaps() {
        var p = WatchProgress()
        // 501 one-second spans 3 s apart, the gap after span 7 only 2 s wide.
        val starts = (0 until 501).map { i -> 60 + i * 4 - (if (i > 7) 1 else 0) }
        val bigClip = YouTubeClip("zjkBMFhNj_g", 0, null)
        for (s in starts) {
            p = p.fold(sample(s), bigClip, 10_000_000).fold(sample(s + 1), bigClip, 10_000_000)
                .fold(sample(s + 1, state = 2), bigClip, 10_000_000)
        }
        assertEquals(500, p.spans.size)
        assertEquals(WatchedSpan((60 + 7 * 4) * 1000L, (60 + 8 * 4 - 1 + 1) * 1000L), p.spans[7])
        assertEquals(501_000 + 2_000, p.watchedMs())
    }
}
