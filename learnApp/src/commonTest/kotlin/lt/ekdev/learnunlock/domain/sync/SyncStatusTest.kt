package lt.ekdev.learnunlock.domain.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.text.Strings

/** FR-19: the home screen's sync status lines. */
class SyncStatusTest {

    private val vilnius = TimeZone.of("Europe/Vilnius")
    private val status = SyncStatus(
        configured = true,
        lastSyncAt = Instant.parse("2026-12-01T07:30:00Z"),
        lastError = SyncErrorKind.OFFLINE,
        queued = 3,
        rejected = 1,
        phoneReviewsDue = 12,
        phoneNewLesson = "Tokens",
        serverReviewsDue = 12,
    )

    @Test
    fun fr19_statusLines() {
        val lines = syncStatusLines(status, vilnius)

        assertTrue(lines.any { it.startsWith(Strings.syncLastSync) && it.contains("09:30") }, "$lines")
        assertTrue("${Strings.syncQueued} 3" in lines, "$lines")
        assertTrue("${Strings.syncRejected} 1" in lines, "$lines")
        assertTrue(Strings.syncErrorOffline in lines, "$lines")
        assertTrue("${Strings.syncOnPhone} 12" in lines, "$lines")
        assertTrue("${Strings.syncServer} 12" in lines, "$lines")
        assertTrue("${Strings.syncNewLesson} Tokens" in lines, "$lines")

        val none = syncStatusLines(status.copy(rejected = 0), vilnius)
        assertFalse(none.any { it.startsWith(Strings.syncRejected) }, "$none")
    }

    @Test
    fun fr19_statusLinesWithoutSettings() {
        val lines = syncStatusLines(SyncStatus(configured = false), vilnius)

        assertEquals(Strings.syncNotConfigured, lines.first())
        assertFalse(lines.any { it.startsWith(Strings.syncServer) })
    }

    @Test
    fun fr19_statusLinesForARejectedToken() {
        val lines = syncStatusLines(status.copy(lastError = SyncErrorKind.UNAUTHORIZED), vilnius)

        assertTrue(Strings.syncErrorUnauthorized in lines)
    }

    @Test
    fun fr19_everyErrorKindHasASentence() {
        val sentences = SyncErrorKind.entries.map { kind ->
            syncStatusLines(status.copy(lastError = kind), vilnius).single { it.startsWith("Last sync failed") || it.startsWith("Last sync stopped") }
        }
        assertEquals(SyncErrorKind.entries.size, sentences.toSet().size)
    }
}
