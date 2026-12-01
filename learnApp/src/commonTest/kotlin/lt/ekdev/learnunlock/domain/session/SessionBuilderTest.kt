package lt.ekdev.learnunlock.domain.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.local.StoredCard
import lt.ekdev.learnunlock.data.local.StoredLesson
import lt.ekdev.learnunlock.data.local.StoredTopic
import lt.ekdev.learnunlock.data.local.inMemoryDriver
import lt.ekdev.learnunlock.data.local.randomUuidV4
import lt.ekdev.learnunlock.domain.fsrs.CardState
import lt.ekdev.learnunlock.domain.fsrs.Fsrs
import lt.ekdev.learnunlock.domain.fsrs.FsrsCard

/**
 * FR-01 on the phone: the backend's session scenarios (`test_fr01_session.py`) with the
 * same data. Content goes through [LocalStore.replaceContent] and answers through
 * [LocalStore.recordReview], as the backend's tests use `POST /reviews`.
 */
class SessionBuilderTest {

    private val vilnius = TimeZone.of("Europe/Vilnius")

    // Local date 2026-12-01 in Vilnius: [2026-11-30T22:00Z, 2026-12-01T22:00Z).
    private val now = Instant.parse("2026-12-01T10:00:00Z")
    private val today = Instant.parse("2026-12-01T08:00:00Z") // a time earlier today for reviews
    private val easyInterval = 8.days

    /** Topics, lessons and cards as the backend would send them; reviews recorded on the phone. */
    private class Content(val store: LocalStore) {
        private val topics = mutableListOf<StoredTopic>()
        private val lessons = mutableListOf<StoredLesson>()
        private val cards = mutableListOf<StoredCard>()
        private var clock = Instant.parse("2026-11-01T00:00:00Z")

        private fun stamp(): String {
            clock += 1.minutes
            return clock.toString()
        }

        // Every change sends the whole content again, like a pull; null keeps the stored limit.
        private suspend fun sync(maxReviews: Int? = null) =
            store.replaceContent(topics.toList(), lessons.toList(), cards.toList(), emptyList(), maxReviews)

        suspend fun setLimit(maxReviews: Int) = sync(maxReviews)

        suspend fun topic(position: Int = 0): String {
            val id = randomUuidV4()
            val at = stamp()
            topics += StoredTopic(id, "topic-$id", "Topic", "phase", position, at, at)
            sync()
            return id
        }

        /** API-created lessons get position max + 1 in their topic (FR-17 seed rule). */
        suspend fun lesson(topicId: String? = null, status: LessonStatus = LessonStatus.ACTIVE): String {
            val topic = topicId ?: topic()
            val id = randomUuidV4()
            val at = stamp()
            val position = lessons.filter { it.topicId == topic }.maxOfOrNull { it.position + 1 } ?: 0
            lessons += StoredLesson(id, topic, "text", "Lesson", "Body", null, null, null, null, status, position, at, at)
            sync()
            return id
        }

        suspend fun setStatus(lessonId: String, status: LessonStatus) = updateLesson(lessonId) { it.copy(status = status) }

        suspend fun setPosition(lessonId: String, position: Int) = updateLesson(lessonId) { it.copy(position = position) }

        private suspend fun updateLesson(lessonId: String, change: (StoredLesson) -> StoredLesson) {
            val i = lessons.indexOfFirst { it.id == lessonId }
            lessons[i] = change(lessons[i])
            sync()
        }

        suspend fun card(lessonId: String): String = cards(lessonId, 1).single()

        suspend fun cards(lessonId: String, count: Int, type: String = "recall"): List<String> {
            val ids = List(count) {
                val id = randomUuidV4()
                val at = stamp()
                val fsrs = FsrsCard(CardState.NEW, null, null, null, Instant.parse(at), null, 0, 0)
                cards += StoredCard(id, lessonId, type, "Q?", "A", null, null, fsrs, at, at)
                id
            }
            sync()
            return ids
        }

        suspend fun review(cardId: String, rating: Int, at: Instant): FsrsCard {
            store.recordReview(cardId, rating, at, durationMs = 5000)
            return assertNotNull(store.card(cardId)).fsrs
        }
    }

    private fun TestScope.content() = Content(LocalStore(inMemoryDriver(), StandardTestDispatcher(testScheduler)))

    /** A card in state `review` due at [due] (rated Easy 8 days before). */
    private suspend fun Content.reviewCard(lessonId: String, due: Instant): String {
        val id = card(lessonId)
        val fsrs = review(id, Fsrs.EASY, due - easyInterval)
        assertEquals(CardState.REVIEW, fsrs.state)
        assertEquals(due, fsrs.due)
        return id
    }

    /** [count] review cards due a minute apart from [start], in a lesson that is never new. */
    private suspend fun Content.dueCards(
        count: Int,
        start: Instant = Instant.parse("2026-11-30T09:00:00Z"),
    ): List<String> {
        val lessonId = lesson()
        val ids = cards(lessonId, count)
        ids.forEachIndexed { i, id ->
            val fsrs = review(id, Fsrs.EASY, start + i.minutes - easyInterval)
            assertEquals(start + i.minutes, fsrs.due)
        }
        return ids
    }

    /** [count] old cards (outside any new lesson) reviewed earlier today. */
    private suspend fun Content.reviewedToday(count: Int, rating: Int = Fsrs.EASY): List<String> {
        val ids = dueCards(count, start = Instant.parse("2026-11-20T09:00:00Z"))
        for (id in ids) review(id, rating, today)
        return ids
    }

    private suspend fun Content.session(
        at: Instant = now,
        zone: TimeZone = vilnius,
        maxReviews: Int = 20,
    ): Session = SessionBuilder.build(store.snapshot(), at, zone, maxReviews)

    @Test
    fun fr01_appBuildsTheSessionOffline() = runTest {
        val content = content()
        val lessonId = content.lesson()
        val first = content.reviewCard(lessonId, Instant.parse("2026-11-30T09:00:00Z"))
        val second = content.reviewCard(lessonId, Instant.parse("2026-12-01T20:00:00Z"))
        content.reviewCard(lessonId, Instant.parse("2026-12-02T09:00:00Z"))

        val s = content.session(at = Instant.parse("2026-12-01T08:00:00Z"))

        assertEquals(LocalDate(2026, 12, 1), s.date)
        assertEquals(Instant.parse("2026-11-30T22:00:00Z"), s.dayStart)
        assertEquals(Instant.parse("2026-12-01T22:00:00Z"), s.dayEnd)
        assertEquals(listOf(first, second), s.reviews)
        assertEquals(2, s.reviewsDueTotal)
        assertEquals(0, s.reviewsDoneToday)
        assertNull(s.newLesson)
    }

    @Test
    fun fr01_appDayBoundaryAndDaylightSaving() = runTest {
        val content = content()
        val at = Instant.parse("2026-12-01T22:30:00Z")
        val cardId = content.reviewCard(content.lesson(), Instant.parse("2026-12-02T21:00:00Z"))

        val inVilnius = content.session(at = at, zone = vilnius)
        val inUtc = content.session(at = at, zone = TimeZone.UTC)

        assertEquals(LocalDate(2026, 12, 2), inVilnius.date)
        assertEquals(listOf(cardId), inVilnius.reviews)
        assertEquals(LocalDate(2026, 12, 1), inUtc.date)
        assertEquals(emptyList(), inUtc.reviews)

        val dst = content.session(at = Instant.parse("2026-10-25T12:00:00Z"))
        assertEquals(LocalDate(2026, 10, 25), dst.date)
        assertEquals(Instant.parse("2026-10-24T21:00:00Z"), dst.dayStart)
        assertEquals(Instant.parse("2026-10-25T22:00:00Z"), dst.dayEnd)
    }

    @Test
    fun fr01_appAppliesThePerDayLimit_atMost20ByDefault() = runTest {
        val content = content()
        val cards = content.dueCards(25)

        val s = content.session()

        assertEquals(cards.take(20), s.reviews)
        assertEquals(25, s.reviewsDueTotal)
        assertEquals(0, s.reviewsDoneToday)
    }

    @Test
    fun fr01_appAppliesThePerDayLimit_limitIsPerLocalDay() = runTest {
        val full = content()
        full.reviewedToday(20)
        full.dueCards(25)

        val s = full.session()

        assertEquals(emptyList(), s.reviews)
        assertEquals(20, s.reviewsDoneToday)
        assertEquals(25, s.reviewsDueTotal)

        val partial = content()
        partial.reviewedToday(5)
        val cards = partial.dueCards(25)

        val p = partial.session()

        assertEquals(cards.take(15), p.reviews)
        assertEquals(5, p.reviewsDoneToday)
        assertEquals(25, p.reviewsDueTotal)
    }

    @Test
    fun fr01_appAppliesThePerDayLimit_againComesBackAfterTheCap() = runTest {
        val content = content()
        content.reviewedToday(19)
        val again = content.dueCards(1, start = Instant.parse("2026-11-25T09:00:00Z")).single()
        assertEquals(CardState.RELEARNING, content.review(again, Fsrs.AGAIN, today).state)
        content.dueCards(25)

        val s = content.session()

        assertEquals(listOf(again), s.reviews)
        assertEquals(20, s.reviewsDoneToday)
        assertEquals(26, s.reviewsDueTotal)
    }

    @Test
    fun fr01_appAppliesThePerDayLimit_sameCardTwiceCountsOnce() = runTest {
        val content = content()
        val twice = content.dueCards(1, start = Instant.parse("2026-11-25T09:00:00Z")).single()
        content.review(twice, Fsrs.AGAIN, today)
        assertEquals(CardState.REVIEW, content.review(twice, Fsrs.EASY, today + 11.minutes).state)
        val cards = content.dueCards(25)

        val s = content.session()

        assertEquals(1, s.reviewsDoneToday)
        assertEquals(cards.take(19), s.reviews)
    }

    @Test
    fun fr01_appLimitComesFromTheLocalStore() = runTest {
        val content = content()
        val cards = content.dueCards(8)

        val limit = content.store.sessionMaxReviews()
        assertEquals(20, limit)
        assertEquals(cards, content.session(maxReviews = limit).reviews)

        content.setLimit(5)

        val stored = content.store.sessionMaxReviews()
        assertEquals(5, stored)
        val s = content.session(maxReviews = stored)
        assertEquals(cards.take(5), s.reviews)
        assertEquals(8, s.reviewsDueTotal)
    }

    @Test
    fun fr01_queuedReviewsCountRejectedOnesDont() = runTest {
        val content = content()
        val due = content.dueCards(25)
        content.reviewedToday(3)
        val rejectedCards = content.dueCards(2, start = Instant.parse("2026-11-20T09:00:00Z"))
        for (id in rejectedCards) {
            val reviewId = content.store.recordReview(id, Fsrs.EASY, today, durationMs = 5000)
            content.store.markRejected(reviewId, "422 validation_error")
            assertEquals(CardState.REVIEW, assertNotNull(content.store.card(id)).fsrs.state)
        }

        val s = content.session()

        assertEquals(3, s.reviewsDoneToday)
        assertEquals(due.take(17), s.reviews)
    }

    @Test
    fun fr01_appPicksTheSameNewLesson_pickOrder() = runTest {
        val content = content()
        val t0 = content.topic(position = 0)
        val t1 = content.topic(position = 1)
        val lessonB = content.lesson(t1)
        val lessonA2 = content.lesson(t0)
        val lessonA1 = content.lesson(t0)
        content.setPosition(lessonA2, 1)
        content.setPosition(lessonA1, 0)
        content.setPosition(lessonB, 0)
        val a1Cards = content.cards(lessonA1, 2)
        content.card(lessonA2)
        content.card(lessonB)

        val s = content.session()

        assertEquals(lessonA1, s.newLesson?.lessonId)
        assertEquals(a1Cards, s.newLesson?.cardIds) // created_at order

        content.setStatus(lessonA1, LessonStatus.ARCHIVED)

        assertEquals(lessonA2, content.session().newLesson?.lessonId)
    }

    @Test
    fun fr01_appPicksTheSameNewLesson_aLessonWithAReviewedCardIsNoLongerNew() = runTest {
        val content = content()
        val topicId = content.topic()
        val lessonA1 = content.lesson(topicId)
        val lessonA2 = content.lesson(topicId)
        val reviewed = content.card(lessonA1)
        val unseen = content.cards(lessonA1, 2)
        val a2Cards = content.cards(lessonA2, 2)
        val yesterday = Instant.parse("2026-11-30T09:00:00Z")
        assertEquals(yesterday + easyInterval, content.review(reviewed, Fsrs.EASY, yesterday).due)

        val s = content.session()

        assertEquals(lessonA2, s.newLesson?.lessonId)
        assertEquals(a2Cards, s.newLesson?.cardIds)
        assertEquals(unseen, s.reviews)
        assertEquals(2, s.reviewsDueTotal)
    }

    @Test
    fun fr01_appPicksTheSameNewLesson_aCardAddedToALearnedLessonIsReviewed() = runTest {
        val content = content()
        val topicId = content.topic()
        val lessonL = content.lesson(topicId)
        val lessonM = content.lesson(topicId)
        repeat(2) { content.reviewCard(lessonL, Instant.parse("2026-12-05T09:00:00Z")) }
        val mCards = content.cards(lessonM, 3)
        val explain = content.cards(lessonL, 1, type = "explain_back").single()

        val s = content.session()

        assertEquals(lessonM, s.newLesson?.lessonId)
        assertEquals(mCards, s.newLesson?.cardIds)
        assertEquals(listOf(explain), s.reviews)
        assertEquals(1, s.reviewsDueTotal)
    }

    @Test
    fun fr01_appPicksTheSameNewLesson_newCardsOfLearnedLessonsUseReviewSlots() = runTest {
        val content = content()
        val added = List(3) {
            val lessonId = content.lesson()
            content.reviewCard(lessonId, Instant.parse("2026-12-05T09:00:00Z"))
            content.card(lessonId)
        }

        val s = content.session(maxReviews = 2)

        assertEquals(added.take(2), s.reviews)
        assertEquals(3, s.reviewsDueTotal)
        assertEquals(0, s.reviewsDoneToday)
        assertNull(s.newLesson)
    }

    @Test
    fun fr01_appPicksTheSameNewLesson_anUntouchedLessonKeepsAllItsCards() = runTest {
        val content = content()
        val lessonId = content.lesson()
        val cards = content.cards(lessonId, 3)

        val s = content.session()

        assertEquals(lessonId, s.newLesson?.lessonId)
        assertEquals(cards, s.newLesson?.cardIds)
        assertEquals(emptyList(), s.reviews)
    }

    @Test
    fun fr01_appPicksTheSameNewLesson_oneNewLessonPerDay() = runTest {
        val content = content()
        val topicId = content.topic()
        val lessonA1 = content.lesson(topicId)
        val lessonA2 = content.lesson(topicId)
        content.card(lessonA2)
        for (id in content.cards(lessonA1, 2)) {
            assertEquals(CardState.REVIEW, content.review(id, Fsrs.EASY, today).state)
        }

        val todays = content.session()

        assertEquals(lessonA1, todays.newLesson?.lessonId)
        assertEquals(emptyList(), todays.newLesson?.cardIds)
        assertEquals(0, todays.reviewsDoneToday)

        val tomorrow = content.session(at = now + 1.days)

        assertEquals(LocalDate(2026, 12, 2), tomorrow.date)
        assertEquals(lessonA2, tomorrow.newLesson?.lessonId)
    }

    @Test
    fun fr01_appPicksTheSameNewLesson_lessonsWithoutCardsAreSkipped() = runTest {
        val content = content()
        val topicId = content.topic()
        content.lesson(topicId)
        val second = content.lesson(topicId)
        content.card(second)

        assertEquals(second, content.session().newLesson?.lessonId)
    }

    @Test
    fun fr01_appPicksTheSameNewLesson_todaysLessonCardsDontUseReviewSlots() = runTest {
        val content = content()
        content.reviewedToday(20)
        val newLesson = content.lesson()
        val learning = content.card(newLesson)
        val unseen = content.card(newLesson)
        assertEquals(CardState.LEARNING, content.review(learning, Fsrs.GOOD, today).state)

        val s = content.session()

        assertEquals(newLesson, s.newLesson?.lessonId)
        assertEquals(setOf(learning, unseen), s.newLesson?.cardIds?.toSet())
        assertEquals(emptyList(), s.reviews)
        assertEquals(20, s.reviewsDoneToday)
    }

    @Test
    fun fr01_appPicksTheSameNewLesson_onlyActiveLessonsCount() = runTest {
        val content = content()
        val yesterday = Instant.parse("2026-11-30T09:00:00Z")
        for (status in listOf(LessonStatus.INBOX, LessonStatus.ARCHIVED)) {
            val lessonId = content.lesson(status = LessonStatus.INBOX)
            content.card(lessonId)
            content.reviewCard(lessonId, yesterday)
            if (status == LessonStatus.ARCHIVED) {
                content.setStatus(lessonId, LessonStatus.ARCHIVED)
                content.review(content.card(lessonId), Fsrs.GOOD, today)
            }
        }

        val s = content.session()

        assertEquals(emptyList(), s.reviews)
        assertEquals(0, s.reviewsDueTotal)
        assertEquals(1, s.reviewsDoneToday) // the archived card's answer still counts
        assertNull(s.newLesson)
    }

    @Test
    fun fr01_appPicksTheSameNewLesson_nothingToLearn() = runTest {
        val content = content()
        content.lesson() // active, no cards

        val s = content.session()

        assertEquals(emptyList(), s.reviews)
        assertEquals(0, s.reviewsDueTotal)
        assertEquals(0, s.reviewsDoneToday)
        assertNull(s.newLesson)
    }

    @Test
    fun fr01_appIdTiesFollowUnsignedUuidOrder() {
        // 0x80… sorts after 0x7f… in Postgres/Python (unsigned bytes); a signed compare would flip them.
        val high = "80000000-0000-4000-8000-000000000000"
        val low = "7fffffff-ffff-4fff-bfff-ffffffffffff"
        val created = Instant.parse("2026-11-01T00:00:00Z")
        val due = Instant.parse("2026-11-30T09:00:00Z")
        val reviewedAt = Instant.parse("2026-11-22T09:00:00Z")
        val snapshot = SessionSnapshot(
            topics = listOf(SnapshotTopic("t", 0)),
            lessons = listOf(
                SnapshotLesson("old", "t", LessonStatus.ACTIVE, 0, created),
                SnapshotLesson(high, "t", LessonStatus.ACTIVE, 1, created),
                SnapshotLesson(low, "t", LessonStatus.ACTIVE, 1, created),
            ),
            cards = listOf(
                SnapshotCard(high, "old", CardState.REVIEW, due, created, "recall", "A", null),
                SnapshotCard(low, "old", CardState.REVIEW, due, created, "recall", "A", null),
                SnapshotCard("c-high", high, CardState.NEW, created, created, "recall", "A", null),
                SnapshotCard("c-low", low, CardState.NEW, created, created, "recall", "A", null),
            ),
            reviews = listOf(
                SnapshotReview("r1", high, reviewedAt, SyncState.SYNCED, 3, false, "typed"),
                SnapshotReview("r2", low, reviewedAt, SyncState.QUEUED, 3, false, "typed"),
            ),
        )

        val s = SessionBuilder.build(snapshot, now, vilnius, 20)

        assertEquals(listOf(low, high), s.reviews)
        assertEquals(low, s.newLesson?.lessonId)
    }

    @Test
    fun fr01_reviewsInInactiveLessonsCountTowardsDoneToday() = runTest {
        val content = content()
        val lessonId = content.lesson()
        for (id in content.cards(lessonId, 2)) {
            content.review(id, Fsrs.EASY, Instant.parse("2026-11-12T09:00:00Z"))
            content.review(id, Fsrs.EASY, today)
        }
        content.setStatus(lessonId, LessonStatus.ARCHIVED)
        val due = content.dueCards(25)

        val s = content.session()

        assertEquals(2, s.reviewsDoneToday)
        assertEquals(due.take(18), s.reviews)
        assertEquals(25, s.reviewsDueTotal)
    }
}
