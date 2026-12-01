package lt.ekdev.learnunlock.domain.share

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource
import lt.ekdev.learnunlock.text.Strings

/** FR-12: the pure parts of sharing a link to the app. */
class ShareTest {

    @Test
    fun fr12_firstWebLinkIsTaken() {
        val long = "https://example.org/" + "a".repeat(2049 - "https://example.org/".length)
        assertEquals(2049, long.length)
        val cases = listOf(
            "Read this: https://example.org/a." to "https://example.org/a",
            "(see https://en.wikipedia.org/wiki/Foo_(bar))" to "https://en.wikipedia.org/wiki/Foo_(bar)",
            "ftp://x.org/f https://a.example/c" to "https://a.example/c",
            "https://user:pw@x.org/ then https://ok.example/" to "https://ok.example/",
            "no link here" to null,
            "Title\nhttps://youtu.be/zjkBMFhNj_g?si=abc" to "https://youtu.be/zjkBMFhNj_g?si=abc",
            "HTTPS://Example.org/A" to "HTTPS://Example.org/A",
            "xhttps://evil.example" to null,
            "https://" to null,
            "https://example.org/\u202Eexe" to null,
            long to null,
        )
        for ((text, expected) in cases) {
            assertEquals(expected, extractSharedUrl(text), "for input: $text")
        }
        assertNull(extractSharedUrl(null))
    }

    @Test
    fun fr12_invisibleFormatCharactersMakeALinkInvalid() {
        for (cf in listOf("\u200B", "\u200D", "\uFEFF", "\u00AD", "\u2060", "\u2066")) {
            assertNull(extractSharedUrl("https://exa${cf}mple.org/a"), "U+${cf[0].code.toString(16)}")
        }
        // The scan goes on to a clean link after an invalid one.
        assertEquals("https://ok.example/", extractSharedUrl("https://a\u200B.example/ https://ok.example/"))
    }

    @Test
    fun fr12_scanIsLinear() {
        val text = "https:".repeat(100_000)
        val mark = TimeSource.Monotonic.markNow()
        assertNull(extractSharedUrl(text))
        assertTrue(mark.elapsedNow().inWholeMilliseconds < 2_000, "took ${mark.elapsedNow()}")
    }

    @Test
    fun fr12_aLinkOfExactly2048CharactersIsTaken() {
        val url = "https://example.org/" + "a".repeat(2048 - "https://example.org/".length)
        assertEquals(url, extractSharedUrl("see $url"))
    }

    @Test
    fun fr12_subjectBecomesACleanNote() {
        val url = "https://example.org/a"
        assertEquals("Some title", shareNote("  Some   title\n", url))
        assertEquals("a b", shareNote("a\u0000b", url))
        assertEquals("a".repeat(500), shareNote("a".repeat(600), url))
        assertNull(shareNote("   ", url))
        assertNull(shareNote(url, url))
        assertNull(shareNote(null, url))
        assertEquals("a b c d", shareNote("a\u200Bb\u202Ec\uFEFFd", url))
        assertEquals("a b c", shareNote("a\u200Bb\u202Ec", url))
        assertNull(shareNote("\u200B\u00AD", url))
    }

    @Test
    fun fr12_noteCutDoesNotSplitASurrogatePair() {
        val emoji = "\uD83D\uDE00"
        assertEquals("a".repeat(499), shareNote("a".repeat(499) + emoji + "b", "https://x.org/"))
    }

    private fun item(n: Int) = QueuedShare(id = "id$n", url = "https://a.example/$n", note = null, sharedAtMs = n.toLong())

    @Test
    fun fr12_queueIsBoundedAndDeduplicated() {
        var q = ShareQueue()
        for (n in 1..MAX_PENDING_SHARES) {
            val r = q.add(item(n))
            assertEquals(ShareQueue.Add.Added, r.outcome)
            q = r.queue
        }
        assertEquals(50, q.items.size)

        val full = q.add(item(51))
        assertEquals(ShareQueue.Add.Full, full.outcome)
        assertEquals(q, full.queue)

        // Duplicate is checked before the size: the first URL again is not "full".
        val dup = q.add(item(1).copy(id = "other"))
        assertEquals(ShareQueue.Add.Duplicate, dup.outcome)
        assertEquals(q, dup.queue)
        assertEquals(1, q.items.count { it.url == "https://a.example/1" })

        // Order is share order.
        assertEquals((1..50).map { "https://a.example/$it" }, q.items.map { it.url })
    }

    @Test
    fun fr12_queueRoundTripsAndDamagedValueIsEmpty() {
        val q = ShareQueue().add(item(1)).queue.add(item(2).copy(note = "Note")).queue
        assertEquals(q, ShareQueue.decode(q.encode()))
        assertEquals(ShareQueue(), ShareQueue.decode("garbage"))
        assertEquals(ShareQueue(), ShareQueue.decode(null))
    }

    @Test
    fun fr12_shareMessagesAndStatusLines() {
        val results = listOf(
            ShareResult.Sent to Strings.shareSent,
            ShareResult.AlreadyQueued to Strings.shareAlreadyQueued,
            ShareResult.Saved(SaveReason.OFFLINE) to Strings.shareSavedOffline,
            ShareResult.Saved(SaveReason.NOT_CONFIGURED) to Strings.shareSavedNoSettings,
            ShareResult.Saved(SaveReason.UNAUTHORIZED) to Strings.shareSavedUnauthorized,
            ShareResult.Rejected to Strings.shareRejected,
            ShareResult.NoLink to Strings.shareNoLink,
            ShareResult.Full to Strings.shareQueueFull,
            ShareResult.DailyLimit to Strings.shareDailyLimit,
        )
        for ((result, text) in results) assertEquals(text, shareToast(result))
        assertEquals(results.size, results.map { it.second }.toSet().size)

        assertEquals(
            listOf("${Strings.sharePending} 2", "${Strings.shareRejectedCount} 1"),
            shareStatusLines(pending = 2, rejected = 1),
        )
        assertEquals(emptyList(), shareStatusLines(pending = 0, rejected = 0))
        assertEquals(listOf("${Strings.shareRejectedCount} 3"), shareStatusLines(pending = 0, rejected = 3))
        assertFalse(shareStatusLines(1, 1).any { it.isBlank() })
    }
}
