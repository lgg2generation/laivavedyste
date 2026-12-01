package lt.ekdev.learnunlock.domain.inbox

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.data.remote.InboxEntryDto
import lt.ekdev.learnunlock.data.remote.LearnJson
import lt.ekdev.learnunlock.data.remote.toInboxEntry
import lt.ekdev.learnunlock.domain.markdown.MarkdownParser
import lt.ekdev.learnunlock.domain.markdown.MdBlock
import lt.ekdev.learnunlock.domain.markdown.MdInline
import lt.ekdev.learnunlock.domain.markdown.isOpenableLink
import lt.ekdev.learnunlock.domain.markdown.visibleTarget
import lt.ekdev.learnunlock.domain.markdown.webHost
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.domain.session.SessionSnapshot
import lt.ekdev.learnunlock.domain.session.SnapshotLesson
import lt.ekdev.learnunlock.testing.StandardInbox
import lt.ekdev.learnunlock.text.Strings

/** Parses one entry of the standard inbox's JSON. */
internal fun inboxEntry(json: String): InboxEntry = LearnJson.decodeFromString(InboxEntryDto.serializer(), json).toInboxEntry()

/** FR-22: rows, the weekly digest, plain-text safety and the home card. */
class InboxEntryTest {

    private val m = inboxEntry(StandardInbox.m)
    private val p = inboxEntry(StandardInbox.p)
    private val d = inboxEntry(StandardInbox.d)
    private val zone = StandardInbox.vilnius

    @Test
    fun fr22_rowsSayWhereADraftCameFrom() {
        assertEquals(
            listOf("MCP transport changes", "example.com", "${Strings.inboxRelevance} 8/10", "MCP spec change", "2026-12-01"),
            inboxRowLines(p, zone).all,
        )
        assertEquals(
            InboxRowLines("MCP transport changes", "example.com", "${Strings.inboxRelevance} 8/10", "MCP spec change", "2026-12-01"),
            inboxRowLines(p, zone),
        )
        assertEquals(listOf("Notes on FSRS", Strings.inboxAddedByHand, "2026-12-01"), inboxRowLines(m, zone).all)
        // 22:30Z on 30 November is already 1 December in Vilnius.
        assertEquals(listOf("Skipped in 2026-W49", Strings.inboxDigest, "2026-12-01"), inboxRowLines(d, zone).all)
    }

    @Test
    fun fr22_relevanceOutsideZeroToTenIsHidden() {
        fun withRelevance(r: Int?) = p.copy(ingest = InboxIngest("https://example.com/a", r, "why"))
        assertEquals("${Strings.inboxRelevance} 0/10", inboxRowLines(withRelevance(0), zone).relevance)
        assertEquals("${Strings.inboxRelevance} 10/10", inboxRowLines(withRelevance(10), zone).relevance)
        for (r in listOf(-1, 11, 9999, Int.MIN_VALUE, null)) {
            val lines = inboxRowLines(withRelevance(r), zone)
            assertNull(lines.relevance, "$r")
            assertEquals(listOf("MCP transport changes", "example.com", "why", "2026-12-01"), lines.all, "$r")
        }
    }

    @Test
    fun fr22_weeklyDigestIsRecognisedAndCanOnlyBeArchived() {
        val card = p.cards.first()
        val notDigests = listOf(
            d.copy(cards = listOf(card)),
            d.copy(ingest = InboxIngest("https://example.com", 3, "x")),
            d.copy(title = "Skipped in 2026-W49 (2)"),
            d.copy(title = "Skipped in 2026-49"),
            d.copy(title = "Skipped in \u0662026-W49"), // Arabic-Indic digit: not ASCII
            m,
            p,
        )
        assertTrue(isWeeklyDigest(d))
        assertEquals(listOf(InboxAction.ARCHIVE), inboxActions(d))
        for (e in notDigests) {
            assertFalse(isWeeklyDigest(e), e.title)
            assertEquals(listOf(InboxAction.APPROVE, InboxAction.ARCHIVE), inboxActions(e))
        }
    }

    @Test
    fun fr22_modelWrittenTextIsShownNotObeyed() {
        val evil = p.copy(
            title = "Fix\u202Egnp.exe",
            ingest = InboxIngest("javascript:alert(1)", 2, "Looks\u200Bsafe"),
            bodyMd = "![x](https://evil.example/x.png) <img src=x onerror=alert(1)>",
        )

        val lines = inboxRowLines(evil, zone)

        assertEquals("Fix" + "\\u202E" + "gnp.exe", lines.title)
        assertEquals("javascript:alert(1)", lines.source)
        assertFalse(isOpenableLink(lines.source))
        assertEquals("Looks" + "\\u200B" + "safe", lines.reason)
        val blocks = MarkdownParser.parse(evil.bodyMd!!)
        val inlines = (blocks.single() as MdBlock.Paragraph).content
        assertTrue(inlines.any { it is MdInline.Image && it.target == "https://evil.example/x.png" })
        assertTrue(inlines.filterIsInstance<MdInline.Text>().any { "<img src=x onerror=alert(1)>" in it.text })
    }

    @Test
    fun fr22_sourceShowsOnlyTheHost() {
        assertEquals("example.com", inboxSource("https://Example.com/mcp"))
        assertEquals("example.com", inboxSource("HTTPS://EXAMPLE.com:8443/a?b#c"))
        assertEquals("[::1]", inboxSource("http://[::1]:8000/x"))
        // Not a link that opens: the URL itself, never a host the link would not open.
        assertEquals("HTTPS://User@EXAMPLE.com:8443/a?b#c", inboxSource("HTTPS://User@EXAMPLE.com:8443/a?b#c"))
        assertEquals("http://", inboxSource("http://"))
        assertEquals("ftp://example.com/x", inboxSource("ftp://example.com/x"))
        assertEquals("https://exa\\u202Emple.com/", inboxSource("https://exa\u202Emple.com/"))
    }

    @Test
    fun fr22_sourceHostCannotBeSpoofed() {
        // A backslash before user info: some parsers see google.com, browsers see evil.example.
        val backslash = "https://evil.example\\@google.com/"
        assertEquals(backslash, inboxSource(backslash))
        assertFalse(isOpenableLink(backslash))
        assertEquals(null, webHost(backslash))
        // Cyrillic U+0435 in place of the Latin e: shown as the whole URL, not as a host.
        val homograph = "https://\u0435xample.com/login"
        assertEquals(homograph, inboxSource(homograph))
        assertFalse(isOpenableLink(homograph))
        assertEquals(null, webHost(homograph))
        // The host shown and the link rule agree.
        assertEquals("example.com", webHost("https://example.com/x"))
        assertTrue(isOpenableLink("https://example.com/x"))
    }

    @Test
    fun fr22_plainTextKeepsEmojiEscapesHiddenCharacters() {
        assertEquals("Ship it \uD83D\uDE80 \\u202Edone", safePlainText("Ship it \uD83D\uDE80 \u202Edone"))
        assertEquals("Kaip \u012Fdiegti MCP?", safePlainText("Kaip \u012Fdiegti MCP?"))
        assertEquals("a\\u200Bb\\u2066c", safePlainText("a\u200Bb\u2066c"))
        assertEquals("x\\uDB40\\uDC41y", safePlainText("x\uDB40\uDC41y"))
        assertEquals("lone \\uD83D end", safePlainText("lone \uD83D end"))
        assertEquals("\\u3164", safePlainText("\u3164"))
        assertEquals("a\nb\tc\\u0007", safePlainText("a\r\nb\tc\u0007"))
        assertEquals("a\nb", safePlainText("a\rb"))
        assertEquals("\\uDC41", safePlainText("\uDC41"))
        assertEquals("\u2764\uFE0F", safePlainText("\u2764\uFE0F"))
        assertEquals("Ship it \\uD83D\\uDE80 \\u202Edone", visibleTarget("Ship it \uD83D\uDE80 \u202Edone"))
    }

    @Test
    fun fr22_homeInboxCard() {
        fun lesson(id: String, status: LessonStatus) =
            SnapshotLesson(id, "t", status, 0, Instant.parse("2026-12-01T10:00:00Z"))
        val snapshot = SessionSnapshot(
            topics = emptyList(),
            lessons = listOf(
                lesson("a", LessonStatus.INBOX),
                lesson("b", LessonStatus.INBOX),
                lesson("c", LessonStatus.ACTIVE),
                lesson("d", LessonStatus.ARCHIVED),
            ),
            cards = emptyList(),
            reviews = emptyList(),
        )

        assertEquals(2, inboxCount(snapshot))
        assertEquals(Strings.inboxEmpty, inboxButtonLabel(0))
        assertEquals(Strings.inboxWaitingOne, inboxButtonLabel(1))
        assertEquals("Inbox: 3 drafts waiting", inboxButtonLabel(3))
        assertEquals(Strings.inboxWaitingMany.replace("%d", "3"), inboxButtonLabel(3))
    }
}
