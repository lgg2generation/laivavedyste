package lt.ekdev.learnunlock.data.local

import app.cash.sqldelight.db.QueryResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.db.LearnDatabase

/** FR-08: the emergency-unlock log reaches databases installed at schema version 1. */
class MigrationTest {

    @Test
    fun fr08_theLogSurvivesTheSchemaUpgrade() = runTest {
        // Schema 1 = today's tables without emergency_unlock.
        val driver = inMemoryDriver()
        driver.execute(null, "DROP TABLE emergency_unlock", 0)
        val store = LocalStore(driver, StandardTestDispatcher(testScheduler))
        val reviewedAt = Instant.parse("2026-11-30T06:00:00Z")
        store.replaceContent(
            topics = emptyList(),
            lessons = emptyList(),
            cards = emptyList(),
            reviewRows = listOf(
                ServerReview("r1", "c1", 3, reviewedAt, 5000, "typed", "x", true, false, "2026-11-30T06:00:01Z"),
            ),
            maxReviews = 20,
        )

        LearnDatabase.Schema.migrate(driver, 1, 2)

        assertEquals(2L, LearnDatabase.Schema.version)
        val columns: List<String?> = driver.executeQuery<List<String?>>(
            identifier = null,
            sql = "PRAGMA table_info(emergency_unlock)",
            mapper = { cursor ->
                val names = mutableListOf<String?>()
                while (cursor.next().value) names += cursor.getString(1)
                QueryResult.Value(names)
            },
            parameters = 0,
        ).value
        assertEquals(listOf<String?>("id", "started_at", "ends_at", "label"), columns)
        val kept = assertNotNull(store.review("r1"))
        assertEquals("c1", kept.cardId)
        assertEquals(reviewedAt, kept.reviewedAt)
        val start = Instant.parse("2026-12-01T06:00:00Z")
        val end = Instant.parse("2026-12-01T06:05:00Z")
        val id = store.recordEmergencyUnlock(start, end, "Instagram")
        val row = store.emergencyUnlocks().single()
        assertEquals(id, row.id)
        assertEquals(start, row.startedAt)
        assertEquals(end, row.endsAt)
        assertEquals("Instagram", row.label)
    }
}
