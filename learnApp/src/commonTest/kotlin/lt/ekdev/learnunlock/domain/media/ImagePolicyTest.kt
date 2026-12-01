package lt.ekdev.learnunlock.domain.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import lt.ekdev.learnunlock.domain.session.LessonStatus

/** FR-23: which image URLs the phone may fetch, and downsampling. */
class ImagePolicyTest {

    @Test
    fun fr23_imageUrlPolicy() {
        val allowed = listOf(
            "https://upload.wikimedia.org/a/b.png",
            "HTTPS://Example.org/x.png",
            "https://example.org:443/x.png",
        )
        val refused = listOf(
            "http://example.org/x.png",
            "https://192.168.1.10/x.png",
            "https://[::1]/x.png",
            "https://localhost/x.png",
            "https://minipc.tail1234.ts.net/x.png",
            "https://printer.local/x.png",
            "https://user@example.org/x.png",
            "https://example.org:8443/x.png",
            "https://example/x.png",
            "https://example.org/" + "a".repeat(2049 - "https://example.org/".length),
            "https://example.org/\u202Ex.png",
            "https://example.org/a b.png",
            "https://minipc.tail1234.ts.net./x.png",
            "https://127.1/x.png",
        )
        assertEquals(2049, refused[9].length)
        for (url in allowed) assertTrue(ImagePolicy.check(url), url)
        for (url in refused) assertFalse(ImagePolicy.check(url), url)
    }

    @Test
    fun fr23_policyEdgeCases() {
        for (url in listOf(
            "https://0x7f.1/x.png", "https://-bad.example.org/x", "https://bad-.example.org/x",
            "https://exa_mple.org/x", "https://exämple.org/x", "https://example.org\\@evil.org/x",
            "https://example.org:/x", "https:///x.png", "https://example.org.local./x", "https://LOCALHOST./x",
            "https://nas.internal/x.png", "https://nas.internal./x.png", "https://router.lan/x.png", "https://router.lan./x.png",
            "https://nas.home.arpa/x.png", "https://nas.home.arpa./x.png", "https://app.localhost/x.png", "https://app.localhost./x.png",
            "https://home.arpa/x.png",
        )) {
            assertFalse(ImagePolicy.check(url), url)
        }
        assertTrue(ImagePolicy.check("https://a-b.example.org./x.png?w=1#f"))
        assertTrue(ImagePolicy.check("https://example.org"))
        assertTrue(ImagePolicy.check("https://plan.example.org/x.png"))
        assertTrue(ImagePolicy.check("https://internal.example.org/x.png"))
    }

    @Test
    fun fr23_onlyActiveImageLessonsLoad() {
        val url = "https://example.org/d.png"
        assertTrue(ImagePolicy.mayLoad("image", LessonStatus.ACTIVE, url))
        assertFalse(ImagePolicy.mayLoad("image", LessonStatus.INBOX, url))
        assertFalse(ImagePolicy.mayLoad("text", LessonStatus.ACTIVE, url))
        assertFalse(ImagePolicy.mayLoad("image", LessonStatus.ACTIVE, null))
    }

    @Test
    fun fr23_largeImagesAreDownsampled() {
        assertEquals(2, sampleSize(4000, 3000, 2048))
        assertEquals(1, sampleSize(2048, 1000, 2048))
        assertEquals(8, sampleSize(8193, 100, 2048))
        assertEquals(64, sampleSize(100_000, 10, 2048))
    }
}
