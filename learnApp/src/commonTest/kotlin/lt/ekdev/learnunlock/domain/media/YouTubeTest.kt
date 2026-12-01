package lt.ekdev.learnunlock.domain.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** FR-16: video ids, the player page and the player size. */
class YouTubeTest {

    private val lessonL = YouTubeClip("zjkBMFhNj_g", startS = 60, endS = 300)

    @Test
    fun fr16_videoIdsOnlyFromAcceptedUrls() {
        val accepted = listOf(
            "https://www.youtube.com/watch?v=zjkBMFhNj_g",
            "https://youtu.be/zjkBMFhNj_g",
            "https://m.youtube.com/watch?v=zjkBMFhNj_g&t=30",
        )
        val refused = listOf(
            "http://www.youtube.com/watch?v=zjkBMFhNj_g",
            "https://vimeo.com/123",
            "https://www.youtube.com/watch?v=short",
            "https://www.youtube.com/watch?v=aaaaaaaaaaa&v=zjkBMFhNj_g",
            "https://evil.example/watch?v=zjkBMFhNj_g",
            "https://youtu.be:8443/zjkBMFhNj_g",
        )
        for (url in accepted) assertEquals("zjkBMFhNj_g", youTubeVideoId(url), url)
        for (url in refused) assertNull(youTubeVideoId(url), url)
    }

    @Test
    fun fr16_videoIdRefusesUserInfoAndOtherPaths() {
        assertNull(youTubeVideoId("https://user@www.youtube.com/watch?v=zjkBMFhNj_g"))
        assertNull(youTubeVideoId("https://www.youtube.com/embed/zjkBMFhNj_g"))
        assertNull(youTubeVideoId("https://youtu.be/zjkBMFhNj_g/extra"))
        assertNull(youTubeVideoId(null))
        assertEquals("zjkBMFhNj_g", youTubeVideoId("HTTPS://WWW.YOUTUBE.COM/watch?v=zjkBMFhNj_g#t=5"))
    }

    @Test
    fun fr16_clipFromLesson() {
        assertEquals(lessonL, YouTubeClip.from("https://www.youtube.com/watch?v=zjkBMFhNj_g", 60, 300))
        assertEquals(YouTubeClip("zjkBMFhNj_g", 0, null), YouTubeClip.from("https://youtu.be/zjkBMFhNj_g", null, null))
        assertNull(YouTubeClip.from("https://vimeo.com/123", 60, 300))
    }

    @Test
    fun fr16_playerPageCarriesAppIdAndClip() {
        val page = assertNotNull(youTubePlayerHtml(lessonL))
        for (part in listOf(
            "videoId:'zjkBMFhNj_g'", "start:60", "end:300,", "autoplay:0", "fs:0", "playsinline:1",
            "host:'https://www.youtube-nocookie.com'", "origin:'https://lt.ekdev.learnunlock'",
        )) {
            assertTrue(part in page, part)
        }
        assertEquals(1, Regex(Regex.escape("<script src=\"https://www.youtube.com/iframe_api\">")).findAll(page).count())

        val open = assertNotNull(youTubePlayerHtml(lessonL.copy(endS = null)))
        assertTrue("start:60" in open)
        assertFalse("end:" in open)

        assertNull(youTubePlayerHtml(lessonL.copy(videoId = "abc'+alert(1)")))
        assertNull(youTubePlayerHtml(lessonL.copy(startS = -5)))
        assertNull(youTubePlayerHtml(lessonL.copy(endS = 60)))
        assertEquals("https://lt.ekdev.learnunlock/", PLAYER_BASE_URL)
    }

    @Test
    fun fr16_placeholderNamesInTheIdAreNotReplaced() {
        val page = assertNotNull(youTubePlayerHtml(lessonL.copy(videoId = "xORIGINabcd")))
        assertTrue("videoId:'xORIGINabcd'" in page)
        assertTrue("origin:'https://lt.ekdev.learnunlock'" in page)
        assertFalse("{{" in page)
    }

    @Test
    fun fr16_cspFramesOnlyThePrivacyHost() {
        val page = assertNotNull(youTubePlayerHtml(lessonL))
        val csp = Regex("Content-Security-Policy\" content=\"([^\"]*)\"").find(page)?.groupValues?.get(1)
        val frameSrc = assertNotNull(csp).split(';').map { it.trim() }.single { it.startsWith("frame-src") }
        assertEquals("frame-src https://www.youtube-nocookie.com", frameSrc)
    }

    @Test
    fun fr16_playerFitsTheScreen() {
        assertEquals(607, playerHeightPx(1080, 2000))
        assertEquals(1000, playerHeightPx(2400, 1000))
        assertEquals(1777, playerWidthPx(1000))
        assertNull(playerHeightPx(355, 2000))
        assertNull(playerHeightPx(1080, 150))
    }
}

/** NFR-04: the progress line and every reason come from Strings. */
class MediaTextTest {
    @Test
    fun fr16_progressLine() {
        assertEquals("Watched of the clip (80% needed): 42%", videoProgressLine(42))
        assertEquals("Watched of the clip (80% needed): 100%", videoProgressLine(130))
        for (reason in UnavailableReason.entries) assertTrue(unavailableText(reason).isNotBlank())
    }
}
