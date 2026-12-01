package lt.ekdev.learnunlock.data.local

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.domain.fsrs.CardState
import lt.ekdev.learnunlock.domain.fsrs.Fsrs
import lt.ekdev.learnunlock.domain.fsrs.FsrsCard
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.domain.session.SyncState

/** FR-10: the local store on an in-memory SQLDelight database. */
class LocalStoreTest {

    private val created = "2026-11-01T10:00:00Z"
    private val t0 = Instant.parse("2026-12-01T06:00:00Z")
    private val uuidV4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

    private fun TestScope.newStore() = LocalStore(inMemoryDriver(), StandardTestDispatcher(testScheduler))

    private fun topic(id: String, name: String = "Topic $id") =
        StoredTopic(id, "slug-$id", name, "core", 0, created, created)

    private fun lesson(id: String, topicId: String = "t") =
        StoredLesson(id, topicId, "text", "Lesson $id", null, null, null, null, null, LessonStatus.ACTIVE, 0, created, created)

    private fun newFsrs() = FsrsCard(CardState.NEW, null, null, null, Instant.parse("2026-11-01T10:00:00Z"), null, 0, 0)

    private fun reviewFsrs(lastReview: Instant, stability: Double = 10.0) = FsrsCard(
        state = CardState.REVIEW, step = null, stability = stability, difficulty = 5.0,
        due = lastReview + 10.days, lastReview = lastReview, reps = 4, lapses = 0,
    )

    private fun card(id: String, fsrs: FsrsCard = newFsrs(), lessonId: String = "l") =
        StoredCard(id, lessonId, "free_text", "Prompt $id", "Answer", null, null, fsrs, created, created)

    private fun serverReview(
        id: String,
        cardId: String,
        reviewedAt: Instant = t0,
        applied: Boolean = true,
        tooFast: Boolean = false,
        rating: Int = Fsrs.GOOD,
    ) = ServerReview(id, cardId, rating, reviewedAt, 4000, "typed", "answer", applied, tooFast, "2026-12-01T06:00:01.234567Z")

    private suspend fun LocalStore.seed(vararg cards: StoredCard, reviews: List<ServerReview> = emptyList()) =
        replaceContent(listOf(topic("t")), listOf(this@LocalStoreTest.lesson("l")), cards.toList(), reviews, maxReviews = 20)

    @Test
    fun fr10_offlineReviewIsScheduledAndQueued() = runTest {
        val store = newStore()
        store.seed(card("c"))

        val id = store.recordReview("c", 3, Instant.parse("2026-12-01T06:00:00.123456Z"), durationMs = 4200)

        val c = assertNotNull(store.card("c")).fsrs
        assertEquals(CardState.LEARNING, c.state)
        assertEquals(1, c.step)
        assertEquals(2.3065, c.stability)
        assertEquals(1, c.reps)
        assertEquals(Instant.parse("2026-12-01T06:10:00.123Z"), c.due)
        val queued = store.queued()
        assertEquals(1, queued.size)
        val r = queued.single()
        assertEquals(id, r.id)
        assertTrue(uuidV4.matches(r.id), "not a lowercase v4 UUID: ${r.id}")
        assertEquals("c", r.cardId)
        assertEquals(3, r.rating)
        assertEquals(Instant.parse("2026-12-01T06:00:00.123Z"), r.reviewedAt)
        assertEquals(true, r.applied)
        assertEquals(false, r.tooFast)
        assertEquals(SyncState.QUEUED, r.syncState)
    }

    @Test
    fun fr18_snapshotCarriesWhatTheSessionNeeds() = runTest {
        val store = newStore()
        val choice = StoredCard(
            "m", "l", "multiple_choice", "Which?", "stdio", "Why", "[\"stdio\",\"gRPC\"]", newFsrs(), created, created,
        )
        val body = StoredLesson("l", "t", "text", "Lesson l", "# L\nRead me.", null, null, null, null, LessonStatus.ACTIVE, 0, created, created)
        store.replaceContent(listOf(topic("t")), listOf(body), listOf(choice, card("c")), emptyList(), maxReviews = 20)

        store.recordReview("m", 1, t0, durationMs = 2000, answerMode = "choice", answerText = "gRPC")
        store.recordReview("c", 3, t0, durationMs = 4000, answerMode = "typed", answerText = "x")

        val snapshot = store.snapshot()
        val m = snapshot.cards.single { it.id == "m" }
        assertEquals("multiple_choice", m.type)
        assertEquals("stdio", m.answer)
        assertEquals("[\"stdio\",\"gRPC\"]", m.optionsJson)
        assertEquals(null, snapshot.cards.single { it.id == "c" }.optionsJson)
        val byCard = snapshot.reviews.associateBy { it.cardId }
        assertEquals(1, byCard.getValue("m").rating)
        assertEquals(true, byCard.getValue("m").tooFast)
        assertEquals("choice", byCard.getValue("m").answerMode)
        assertEquals(3, byCard.getValue("c").rating)
        assertEquals(false, byCard.getValue("c").tooFast)
        assertEquals("typed", byCard.getValue("c").answerMode)
        assertEquals(body, store.lesson("l"))
        assertEquals(null, store.lesson("missing"))
    }

    @Test
    fun fr10_queueKeepsTheRecordedOrder() = runTest {
        val store = newStore()
        store.seed(card("a"), card("b"))

        val first = store.recordReview("a", 3, t0, durationMs = 5000)
        val second = store.recordReview("b", 3, t0 + 1.minutes, durationMs = 2999)
        val third = store.recordReview("a", 3, t0 + 2.minutes, durationMs = 3000)

        val queued = store.queued()
        assertEquals(listOf(first, second, third), queued.map { it.id })
        assertEquals(listOf("a", "b", "a"), queued.map { it.cardId })
        assertEquals(listOf(false, true, false), queued.map { it.tooFast })
    }

    @Test
    fun fr10_olderOfflineReviewIsHistoryOnly() = runTest {
        val store = newStore()
        store.seed(card("c", reviewFsrs(lastReview = t0)))
        val before = assertNotNull(store.card("c"))

        val id = store.recordReview("c", 1, Instant.parse("2026-11-30T06:00:00Z"), durationMs = 4000)

        assertEquals(before, store.card("c"))
        val r = store.queued().single()
        assertEquals(id, r.id)
        assertEquals(false, r.applied)
    }

    @Test
    fun fr10_reviewOfAnUnknownCard() = runTest {
        val store = newStore()
        store.seed(card("c"))

        assertFailsWith<IllegalArgumentException> { store.recordReview("missing", 3, t0, durationMs = 4000) }

        assertEquals(emptyList(), store.queued())
        assertEquals(StoredStatus(queued = 0, rejected = 0), store.status())
    }

    @Test
    fun fr15_recordingWithAGivenId() = runTest {
        val store = newStore()
        store.seed(card("e1"))
        val given = "3f2b8c1e-4d5a-4b6c-8d7e-9f0a1b2c3d4e"

        val id = store.recordReview("e1", 3, t0, durationMs = 4000, answerMode = "typed", answerText = "x", id = given)

        assertEquals(given, id)
        assertEquals(given, store.queued().single().id)
        val cardAfterFirst = store.card("e1")
        assertFailsWith<IllegalArgumentException> {
            store.recordReview("e1", 3, t0 + 1.minutes, durationMs = 4000, id = given)
        }
        assertFailsWith<IllegalArgumentException> {
            store.recordReview("e1", 3, t0 + 1.minutes, durationMs = 4000, id = "not-a-uuid")
        }
        assertFailsWith<IllegalArgumentException> {
            store.recordReview("e1", 3, t0 + 1.minutes, durationMs = 4000, id = "3F2B8C1E-4D5A-4B6C-8D7E-9F0A1B2C3D4E")
        }
        assertEquals(1, store.queued().size)
        assertEquals(cardAfterFirst, store.card("e1"))
    }

    @Test
    fun fr10_markingAReviewSyncedChangesOnlyTheReview() = runTest {
        val store = newStore()
        store.seed(card("a"))
        val r1 = store.recordReview("a", 3, t0, durationMs = 4000)
        val cardBefore = assertNotNull(store.card("a"))

        // Server values differ from the local ones (applied true, too_fast false), so storing them shows.
        store.markSynced(serverReview(r1, "a", applied = false, tooFast = true))

        assertEquals(emptyList(), store.queued())
        val row = assertNotNull(store.review(r1))
        assertEquals(SyncState.SYNCED, row.syncState)
        assertEquals(false, row.applied)
        assertEquals(true, row.tooFast)
        assertEquals("2026-12-01T06:00:01.234567Z", row.createdAt)
        assertEquals(cardBefore, store.card("a"))
    }

    @Test
    fun fr10_serverStateWithQueuedReviewsReplayedOnTop() = runTest {
        val store = newStore()
        store.seed(card("a"))
        val r1 = store.recordReview("a", 3, t0, durationMs = 4000)
        val r2At = t0 + 10.minutes
        val r2 = store.recordReview("a", 3, r2At, durationMs = 4000)
        store.markSynced(serverReview(r1, "a"))
        val local = assertNotNull(store.card("a")).fsrs
        val s = Fsrs.reviewCard(newFsrs(), 3, t0).copy(stability = 3.0)
        assertTrue(s.stability != local.stability)

        store.applyServerCard(card("a", s))

        assertEquals(Fsrs.reviewCard(s, 3, r2At), assertNotNull(store.card("a")).fsrs)
        assertEquals(listOf(r2), store.queued().map { it.id })

        store.markSynced(serverReview(r2, "a", reviewedAt = r2At))
        val s2 = reviewFsrs(lastReview = r2At, stability = 7.5)
        store.applyServerCard(card("a", s2))

        assertEquals(s2, assertNotNull(store.card("a")).fsrs)
    }

    @Test
    fun fr10_queuedReviewOlderThanTheServersLastReviewIsReplayedAsHistory() = runTest {
        val store = newStore()
        store.seed(card("a"))
        val r = store.recordReview("a", 3, Instant.parse("2026-11-30T06:00:00Z"), durationMs = 4000)
        val s = reviewFsrs(lastReview = Instant.parse("2026-12-01T06:00:00Z"))

        store.applyServerCard(card("a", s))

        assertEquals(s, assertNotNull(store.card("a")).fsrs)
        assertEquals(listOf(r), store.queued().map { it.id })
        assertEquals(false, assertNotNull(store.review(r)).applied)
    }

    @Test
    fun fr10_replacingContent() = runTest {
        val store = newStore()
        val pulledAt = Instant.parse("2026-11-29T06:00:00Z")
        store.replaceContent(
            topics = listOf(topic("t", name = "Old name")),
            lessons = listOf(lesson("l")),
            cards = listOf(card("a"), card("x")),
            reviewRows = listOf(serverReview("p", "a", reviewedAt = pulledAt, applied = true)),
            maxReviews = 20,
        )
        val rAt = t0
        val r = store.recordReview("a", 3, rAt, durationMs = 4000)
        val s = reviewFsrs(lastReview = Instant.parse("2026-11-30T06:00:00Z"), stability = 12.0)

        store.replaceContent(
            topics = listOf(topic("t", name = "New name")),
            lessons = listOf(lesson("l")),
            cards = listOf(card("a", s), card("b")),
            reviewRows = listOf(
                serverReview("p", "a", reviewedAt = pulledAt, applied = false),
                serverReview("n", "b", reviewedAt = pulledAt),
            ),
            maxReviews = 5,
        )

        assertEquals(listOf("New name"), store.topics().map { it.name })
        val snapshot = store.snapshot()
        assertEquals(setOf("a", "b"), snapshot.cards.map { it.id }.toSet())
        assertEquals(Fsrs.reviewCard(s, 3, rAt), assertNotNull(store.card("a")).fsrs)
        assertEquals(1, snapshot.reviews.count { it.id == "p" })
        val p = assertNotNull(store.review("p"))
        assertEquals(false, p.applied)
        assertEquals(SyncState.SYNCED, p.syncState)
        assertEquals(SyncState.SYNCED, assertNotNull(store.review("n")).syncState)
        assertEquals(listOf(r), store.queued().map { it.id })
        assertEquals(5, store.sessionMaxReviews())
    }

    @Test
    fun fr10_pulledReviewSettlesAQueuedOrRejectedRow() = runTest {
        val store = newStore()
        store.seed(card("a"), card("b"))
        val r1 = store.recordReview("a", 3, t0, durationMs = 4000)
        val r2 = store.recordReview("b", 3, t0, durationMs = 4000)
        store.markRejected(r2, "409 id_conflict")
        val s = Fsrs.reviewCard(newFsrs(), 3, t0).copy(stability = 2.0)

        store.replaceContent(
            topics = listOf(topic("t")),
            lessons = listOf(lesson("l")),
            cards = listOf(card("a", s), card("b")),
            reviewRows = listOf(serverReview(r1, "a"), serverReview(r2, "b")),
            maxReviews = 20,
        )

        assertEquals(emptyList(), store.queued())
        assertEquals(StoredStatus(queued = 0, rejected = 0), store.status())
        assertEquals(SyncState.SYNCED, assertNotNull(store.review(r1)).syncState)
        val row2 = assertNotNull(store.review(r2))
        assertEquals(SyncState.SYNCED, row2.syncState)
        assertEquals(null, row2.rejectReason)
        assertEquals(s, assertNotNull(store.card("a")).fsrs)
    }

    @Test
    fun fr10_rejectedReviewsLeaveTheQueue() = runTest {
        val store = newStore()
        store.seed(card("a"), card("b"))
        val r1 = store.recordReview("a", 3, t0, durationMs = 4000)
        val r2 = store.recordReview("b", 3, t0, durationMs = 4000)

        store.markRejected(r1, "409 id_conflict")

        assertEquals(listOf(r2), store.queued().map { it.id })
        assertEquals(StoredStatus(queued = 1, rejected = 1), store.status())
        val row = assertNotNull(store.review(r1))
        assertEquals(SyncState.REJECTED, row.syncState)
        assertEquals("409 id_conflict", row.rejectReason)
    }

    @Test
    fun fr10_markSyncedLeavesARejectedRowAlone() = runTest {
        val store = newStore()
        store.seed(card("a"))
        val r = store.recordReview("a", 3, t0, durationMs = 4000)
        store.markRejected(r, "409 id_conflict")

        store.markSynced(serverReview(r, "a"))

        val row = assertNotNull(store.review(r))
        assertEquals(SyncState.REJECTED, row.syncState)
        assertEquals(StoredStatus(queued = 0, rejected = 1), store.status())
    }

    @Test
    fun fr10_replacingContentIsAllOrNothing() = runTest {
        val store = newStore()
        store.seed(card("a"))
        val r = store.recordReview("a", 3, t0, durationMs = 4000)
        val before = store.snapshot()
        val cardBefore = store.card("a")

        assertFails {
            store.replaceContent(
                topics = listOf(topic("t2"), topic("t2")),
                lessons = listOf(lesson("l2", topicId = "t2")),
                cards = listOf(card("b", lessonId = "l2")),
                reviewRows = emptyList(),
                maxReviews = 7,
            )
        }
        assertFails {
            store.replaceContent(listOf(topic("t")), listOf(lesson("l")), listOf(card("a"), card("a")), emptyList(), 7)
        }
        assertFailsWith<IllegalArgumentException> {
            store.replaceContent(
                listOf(topic("t")), listOf(lesson("l")), listOf(card("a")),
                listOf(serverReview("p", "a"), serverReview("p", "a")), 7,
            )
        }

        assertEquals(before, store.snapshot())
        assertEquals(cardBefore, store.card("a"))
        assertEquals(listOf(r), store.queued().map { it.id })
        assertEquals(20, store.sessionMaxReviews())
    }

    @Test
    fun fr07_snapshotReportsWhetherAnAnswerWasTyped() = runTest {
        val store = newStore()
        store.seed(card("t1"), card("t6"), card("t11"))
        store.recordReview("t1", 3, t0, durationMs = 5000, answerMode = "typed", answerText = null)
        store.recordReview("t6", 3, t0, durationMs = 5000, answerMode = "typed", answerText = "   ")
        store.recordReview("t11", 3, t0, durationMs = 5000, answerMode = "typed", answerText = "x")

        val byCard = store.snapshot().reviews.associateBy { it.cardId }

        assertEquals(false, byCard.getValue("t1").hasAnswerText)
        assertEquals(false, byCard.getValue("t6").hasAnswerText)
        assertEquals(true, byCard.getValue("t11").hasAnswerText)
    }

    @Test
    fun fr08_emergencyUnlocksAreLoggedAndReadBackInOrder() = runTest {
        val store = newStore()
        val late = Instant.parse("2026-12-02T06:00:00Z")
        store.recordEmergencyUnlock(late, late + 5.minutes, "YouTube")
        store.recordEmergencyUnlock(t0, t0 + 5.minutes, "Instagram")

        val rows = store.emergencyUnlocks()

        assertEquals(listOf("Instagram", "YouTube"), rows.map { it.label })
        assertEquals(listOf(t0, late), rows.map { it.startedAt })
        assertEquals(listOf(t0 + 5.minutes, late + 5.minutes), rows.map { it.endsAt })
        assertTrue(rows.all { uuidV4.matches(it.id) })
    }
}
