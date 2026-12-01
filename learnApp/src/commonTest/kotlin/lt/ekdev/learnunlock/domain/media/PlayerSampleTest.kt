package lt.ekdev.learnunlock.domain.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** FR-16: strict player samples, foreign videos, errors and the 30 s timeout. */
class PlayerSampleTest {

    private val clipL = YouTubeClip("zjkBMFhNj_g", 60, 300)

    // As evaluateJavascript hands it back: the JSON encoding of the string luSample() returns.
    private fun js(obj: String): String = "\"" + obj.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    @Test
    fun fr16_samplesParsedStrictly() {
        val first = assertNotNull(parsePlayerSample(js("{\"t\":61.25,\"d\":300,\"s\":1,\"e\":null}")))
        assertEquals(PlayerSample(tMs = 61_250, durationMs = 300_000, state = 1, error = null, videoId = null), first)

        val second = assertNotNull(parsePlayerSample(js("{\"t\":10,\"d\":300,\"s\":2,\"e\":150}")))
        assertEquals(2, second.state)
        assertEquals(150, second.error)
        assertEquals(UnavailableReason.EMBED_BLOCKED, playerErrorReason(second.error))

        val foreign = assertNotNull(
            parsePlayerSample(js("{\"t\":5,\"d\":300,\"s\":1,\"e\":null,\"u\":\"https://www.youtube.com/watch?v=aaaaaaaaaaa\"}")),
        )
        assertEquals("aaaaaaaaaaa", foreign.videoId)
        assertFalse(sampleFits(foreign, clipL))
        val own = assertNotNull(
            parsePlayerSample(js("{\"t\":5,\"d\":300,\"s\":1,\"e\":null,\"u\":\"https://www.youtube.com/watch?v=zjkBMFhNj_g\"}")),
        )
        assertTrue(sampleFits(own, clipL))
        assertTrue(sampleFits(first, clipL))

        val rejected = listOf(
            null,
            "{\"t\":1,\"d\":2,\"s\":1}",
            js("{\"t\":-1,\"d\":300,\"s\":1}"),
            js("{\"t\":90000,\"d\":300,\"s\":1}"),
            js("{\"t\":1,\"d\":300,\"s\":7}"),
            js("{\"t\":\"1\",\"d\":300,\"s\":1}"),
            js("not json"),
            "not json",
            js("{\"t\":1,\"d\":300,\"s\":1.5}"),
            js("{\"t\":1,\"d\":300,\"s\":1,\"e\":\"x\"}"),
            js("{\"t\":1,\"d\":300,\"s\":1,\"u\":5}"),
            js("[1,2]"),
            "null",
        )
        for (raw in rejected) assertNull(parsePlayerSample(raw), raw)
    }

    @Test
    fun fr16_errorReasons() {
        assertEquals(UnavailableReason.BAD_REQUEST, playerErrorReason(2))
        assertEquals(UnavailableReason.PLAYER_ERROR, playerErrorReason(5))
        assertEquals(UnavailableReason.NOT_FOUND, playerErrorReason(100))
        assertEquals(UnavailableReason.EMBED_BLOCKED, playerErrorReason(101))
        assertEquals(UnavailableReason.EMBED_BLOCKED, playerErrorReason(150))
        assertEquals(UnavailableReason.PLAYER_ERROR, playerErrorReason(42))
        assertNull(playerErrorReason(null))
    }

    @Test
    fun fr16_playerGivesUpAfter30s() {
        assertFalse(playerTimedOut(loadedAtMs = 0, nowMs = 29_999, readySeen = false))
        assertTrue(playerTimedOut(loadedAtMs = 0, nowMs = 30_000, readySeen = false))
        assertFalse(playerTimedOut(loadedAtMs = 0, nowMs = 60_000, readySeen = true))
    }
}
