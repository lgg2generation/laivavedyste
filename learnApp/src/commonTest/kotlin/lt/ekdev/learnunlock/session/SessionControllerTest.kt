package lt.ekdev.learnunlock.session

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.local.ServerReview
import lt.ekdev.learnunlock.data.local.StoredCard
import lt.ekdev.learnunlock.data.local.StoredLesson
import lt.ekdev.learnunlock.data.local.StoredTopic
import lt.ekdev.learnunlock.data.local.inMemoryDriver
import lt.ekdev.learnunlock.domain.fsrs.CardState
import lt.ekdev.learnunlock.domain.fsrs.Fsrs
import lt.ekdev.learnunlock.domain.fsrs.FsrsCard
import lt.ekdev.learnunlock.domain.session.CardKind
import lt.ekdev.learnunlock.domain.session.CardStep
import lt.ekdev.learnunlock.domain.session.LessonInfo
import lt.ekdev.learnunlock.domain.session.LessonPurpose
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.domain.session.Phase
import lt.ekdev.learnunlock.domain.session.SessionBuilder
import lt.ekdev.learnunlock.domain.session.SessionPlan
import lt.ekdev.learnunlock.domain.session.SessionState
import lt.ekdev.learnunlock.domain.session.SessionSummary
import lt.ekdev.learnunlock.text.Strings

/** The in-memory driver with switches: [failQueries] makes every read throw, [rejectReviewInsert] makes the review insert throw IllegalArgumentException. */
class FlakyDriver(private val inner: SqlDriver) : SqlDriver by inner {
    var failQueries = false
    var rejectReviewInsert = false

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        if (failQueries) throw IllegalStateException("disk I/O error")
        return inner.executeQuery(identifier, sql, mapper, parameters, binders)
    }

    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> {
        if (rejectReviewInsert && sql.trimStart().startsWith("INSERT INTO review")) throw IllegalArgumentException("constraint")
        return inner.execute(identifier, sql, parameters, binders)
    }
}

/**
 * FR-18 scenarios on the in-memory store with a test clock, zone Europe/Vilnius and a
 * counting `onReviewRecorded`. The **standard store**: topic T; lessons X and Y (every
 * card reviewed before today) and the new lesson L; review cards x1, x2 (X) and y1 (Y)
 * due 05:00, 05:30 and 05:40; L's cards l1 (recall) and l2 (multiple choice), both new.
 */
class SessionControllerTest {

    private val vilnius = TimeZone.of("Europe/Vilnius")
    private val t0 = Instant.parse("2026-12-01T06:00:00Z")
    private var now = t0
    private val clock = object : Clock {
        override fun now(): Instant = this@SessionControllerTest.now
    }
    private var recorded = 0
    private var afterRecord: () -> Unit = {}
    private val l2 = "00000000-0000-4000-8000-000000000012"

    private fun at(minute: Int) = "2026-11-01T10:${minute.toString().padStart(2, '0')}:00Z"

    private val topics = listOf(StoredTopic("T", "t", "T", "phase", 0, at(0), at(0)))
    private fun lesson(id: String, position: Int, minute: Int, body: String? = "Body $id", status: LessonStatus = LessonStatus.ACTIVE) =
        StoredLesson(id, "T", "text", "Lesson $id", body, null, null, null, null, status, position, at(minute), at(minute))

    private val lessonX = lesson("X", 0, 1)
    private val lessonY = lesson("Y", 1, 2)
    private val lessonL = lesson("L", 2, 3, body = "# L\nRead me.")

    private fun reviewFsrs(due: String) = FsrsCard(
        CardState.REVIEW, null, 10.0, 5.0, Instant.parse(due), Instant.parse("2026-11-20T06:00:00Z"), 4, 0,
    )

    private val newFsrs = FsrsCard(CardState.NEW, null, null, null, Instant.parse("2026-11-01T10:00:00Z"), null, 0, 0)

    private fun recall(id: String, lessonId: String, fsrs: FsrsCard, minute: Int) =
        StoredCard(id, lessonId, "recall", "Prompt $id", "Answer $id", "Why $id", null, fsrs, at(minute), at(minute))

    private val x1 = recall("x1", "X", reviewFsrs("2026-12-01T05:00:00Z"), 4)
    private val x2 = recall("x2", "X", reviewFsrs("2026-12-01T05:30:00Z"), 5)
    private val y1 = recall("y1", "Y", reviewFsrs("2026-12-01T05:40:00Z"), 6)
    private val l1 = StoredCard(
        "l1", "L", "recall", "What does RAG stand for?", "Retrieval-augmented generation", "See lesson L", null,
        newFsrs, at(7), at(7),
    )
    private val l2Card = StoredCard(
        l2, "L", "multiple_choice", "Which MCP transport runs a local server?", "stdio", null,
        "[\"stdio\", \"HTTP+SSE\", \"gRPC\"]", newFsrs, at(8), at(8),
    )
    private val history = listOf("x1", "x2", "y1").map {
        ServerReview("h-$it", it, 3, Instant.parse("2026-11-20T06:00:00Z"), 5000, "typed", "a", true, false, "2026-11-20T06:00:01Z")
    }

    private val standardLessons = listOf(lessonX, lessonY, lessonL)
    private val standardCards = listOf(x1, x2, y1, l1, l2Card)

    private inner class Harness(val scope: TestScope, val driver: FlakyDriver, val store: LocalStore) {
        var controller = newController()

        fun newController() = SessionController(store, clock, vilnius, scope, onReviewRecorded = {
            recorded++
            afterRecord()
        })

        val state: SessionState get() = controller.state.value
        val card: SessionState.Card get() = assertIs<SessionState.Card>(state, "expected a card, was $state")

        fun open() {
            controller.open()
            scope.advanceUntilIdle()
        }

        fun send(vararg actions: SessionAction) {
            for (a in actions) controller.send(a)
            scope.advanceUntilIdle()
        }

        fun after(d: Duration, action: SessionAction) {
            now += d
            send(action)
        }

        /** Recall: revealed 5 s after shown and rated Good. Choice: the right option 5 s after shown, then Continue. */
        fun answerRight() {
            val c = card
            when (val kind = c.card.kind) {
                CardKind.Recall -> {
                    after(5.seconds, SessionAction.Reveal)
                    send(SessionAction.Rate(3))
                }
                is CardKind.Choice -> {
                    after(5.seconds, SessionAction.Pick(assertNotNull(c.card.answer)))
                    assertTrue(kind.options.isNotEmpty())
                    send(SessionAction.Continue)
                }
                CardKind.Explain -> {
                    send(SessionAction.Type("x"))
                    after(5.seconds, SessionAction.Check)
                    send(SessionAction.RateMyself)
                    send(SessionAction.Rate(3))
                }
            }
        }

        fun rateAgain() {
            after(5.seconds, SessionAction.Reveal)
            send(SessionAction.Rate(1))
        }

        suspend fun storedPlan(): SessionPlan = assertNotNull(SessionPlan.decode(store.metaValue(SessionPlan.META_KEY)))

        fun shown(): String = when (val s = state) {
            is SessionState.Card -> "card ${s.card.id}"
            is SessionState.Lesson -> "lesson ${s.lesson.id} ${s.purpose::class.simpleName}"
            is SessionState.Complete -> "complete ${s.nothingToLearn}"
            SessionState.Loading -> "loading"
            is SessionState.Failed -> "failed ${s.message}"
        }
    }

    private suspend fun TestScope.harness(
        lessons: List<StoredLesson> = standardLessons,
        cards: List<StoredCard> = standardCards,
        reviews: List<ServerReview> = history,
        empty: Boolean = false,
    ): Harness {
        val driver = FlakyDriver(inMemoryDriver())
        val store = LocalStore(driver, StandardTestDispatcher(testScheduler))
        if (!empty) store.replaceContent(topics, lessons, cards, reviews, maxReviews = 20)
        return Harness(this, driver, store)
    }

    private suspend fun Harness.settleReviewsAndReadLesson() {
        open()
        repeat(3) { answerRight() }
        assertEquals("lesson L NewLesson", shown())
        send(SessionAction.LessonRead)
    }

    @Test
    fun fr18_reviewsThenLessonThenItsCards() = runTest {
        val h = harness()
        h.open()

        val seen = mutableListOf<String>()
        while (h.state !is SessionState.Complete && seen.size < 20) {
            when (val s = h.state) {
                is SessionState.Card -> {
                    seen += "card ${s.card.id} ${s.phase}" + if (s.card.kind is CardKind.Choice) " choice" else ""
                    h.answerRight()
                }
                is SessionState.Lesson -> {
                    assertEquals(LessonPurpose.NewLesson, s.purpose)
                    assertEquals("# L\nRead me.", s.lesson.bodyMd)
                    seen += "lesson ${s.lesson.id}"
                    h.send(SessionAction.LessonRead)
                }
                else -> error("unexpected $s")
            }
        }

        assertEquals(
            listOf(
                "card x1 REVIEWS", "card y1 REVIEWS", "card x2 REVIEWS", "lesson L",
                "card $l2 LESSON_CARDS choice", "card l1 LESSON_CARDS",
            ),
            seen,
        )
        assertEquals(SessionState.Complete(nothingToLearn = false), h.state)
        assertEquals(listOf("x1", "y1", "x2", l2, "l1"), h.store.queued().map { it.cardId })
        val plan = h.storedPlan()
        assertEquals(listOf("x1", "x2", "y1"), plan.reviewCardIds)
        assertEquals("L", plan.lessonId)
        assertEquals(listOf("l1", l2), plan.lessonCardIds)
    }

    @Test
    fun fr18_recallCardRecordsTheTypedAnswer() = runTest {
        val h = harness()
        h.open()
        val before = assertNotNull(h.store.card("x1")).fsrs

        h.send(SessionAction.Type("retrieval augmented"))
        now = Instant.parse("2026-12-01T06:00:05.250Z")
        h.send(SessionAction.Reveal)
        val revealed = h.card
        assertEquals("x1", revealed.card.id)
        assertEquals("Answer x1", revealed.card.answer)
        assertEquals(CardStep.Revealed("retrieval augmented", now), revealed.step)
        now = Instant.parse("2026-12-01T06:00:09Z")
        h.send(SessionAction.Rate(3))

        val r = h.store.queued().single()
        assertEquals("x1", r.cardId)
        assertEquals(3, r.rating)
        assertEquals(now, r.reviewedAt)
        assertEquals(5250L, r.durationMs)
        assertEquals("typed", r.answerMode)
        assertEquals("retrieval augmented", r.answerText)
        assertEquals(false, r.tooFast)
        assertEquals(Fsrs.reviewCard(before, 3, now), assertNotNull(h.store.card("x1")).fsrs)
        assertEquals(1, recorded)
    }

    @Test
    fun fr18_noRatingBeforeTheAnswerIsShown() = runTest {
        val h = harness()
        h.open()
        val shown = h.state

        h.after(2.seconds, SessionAction.Rate(3))
        assertEquals(shown, h.state)
        assertEquals(emptyList(), h.store.queued())
        assertEquals(0, recorded)

        h.after(3.seconds, SessionAction.Reveal)
        val revealed = h.state
        h.after(4.seconds, SessionAction.Reveal)
        assertEquals(revealed, h.state)
    }

    @Test
    fun fr18_aDoubleTapRecordsOneAnswer() = runTest {
        val h = harness()
        h.open()
        h.after(5.seconds, SessionAction.Reveal)

        h.send(SessionAction.Rate(3), SessionAction.Rate(3))

        assertEquals(1, h.store.queued().count { it.cardId == "x1" })
        assertEquals("card y1", h.shown())

        repeat(2) { h.answerRight() }
        h.send(SessionAction.LessonRead)
        assertEquals("card $l2", h.shown())
        now += 5.seconds
        h.send(SessionAction.Pick("stdio"), SessionAction.Pick("stdio"))
        assertEquals(1, h.store.queued().count { it.cardId == l2 })
        assertEquals(CardStep.Graded("stdio", correct = true, detour = null), h.card.step)
    }

    @Test
    fun fr18_answerTextAndDurationAreMadeSafeToSend() = runTest {
        val h = harness()
        h.open()

        h.after(25.hours, SessionAction.Reveal)
        h.send(SessionAction.Rate(2))

        val r = h.store.queued().single()
        assertEquals("typed", r.answerMode)
        assertNull(r.answerText)
        assertEquals(86_400_000L, r.durationMs)
    }

    @Test
    fun fr18_multipleChoiceIsGraded() = runTest {
        val right = harness()
        right.settleReviewsAndReadLesson()
        val card = right.card
        assertEquals(CardKind.Choice(listOf("HTTP+SSE", "stdio", "gRPC")), card.card.kind)

        right.after(4.seconds, SessionAction.Pick("stdio"))

        val r = right.store.queued().last()
        assertEquals(l2, r.cardId)
        assertEquals(3, r.rating)
        assertEquals("choice", r.answerMode)
        assertEquals("stdio", r.answerText)
        assertEquals(4000L, r.durationMs)
        assertEquals(CardStep.Graded("stdio", correct = true, detour = null), right.card.step)

        now = t0
        val wrong = harness()
        wrong.settleReviewsAndReadLesson()
        assertEquals(CardKind.Choice(listOf("HTTP+SSE", "stdio", "gRPC")), wrong.card.card.kind)
        wrong.after(4.seconds, SessionAction.Pick("gRPC"))

        val w = wrong.store.queued().last()
        assertEquals(1, w.rating)
        assertEquals("gRPC", w.answerText)
        val graded = wrong.card
        assertEquals("stdio", graded.card.answer)
        val step = assertIs<CardStep.Graded>(graded.step)
        assertEquals("gRPC", step.picked)
        assertEquals(false, step.correct)
    }

    @Test
    fun fr18_cardsThatCannotBeMultipleChoiceAreShownAsRecall() = runTest {
        fun mc(id: String, options: String, answer: String, minute: Int) =
            StoredCard(id, "L", "multiple_choice", "Prompt $id", answer, null, options, newFsrs, at(minute), at(minute))
        val cards = listOf(
            mc("m1", "[\"only\"]", "only", 10),
            mc("m2", "[\"a\", \"b\"]", "c", 11),
            mc("m3", "not json", "a", 12),
            StoredCard("k1", "L", "code", "Prompt k1", "Answer k1", null, null, newFsrs, at(13), at(13)),
        )
        val h = harness(lessons = listOf(lessonL), cards = cards, reviews = emptyList())
        h.open()
        assertEquals("lesson L NewLesson", h.shown())
        h.send(SessionAction.LessonRead)

        for (expected in listOf("m1", "m2", "m3", "k1")) {
            val c = h.card
            assertEquals(expected, c.card.id)
            assertEquals(CardKind.Recall, c.card.kind)
            assertEquals("Prompt $expected", c.card.prompt)
            h.answerRight()
        }

        assertEquals(listOf("typed", "typed", "typed", "typed"), h.store.queued().map { it.answerMode })
    }

    @Test
    fun fr18_fastAnswersAreRecordedNotRefused() = runTest {
        val h = harness()
        h.open()

        h.after(2.seconds, SessionAction.Reveal)
        h.send(SessionAction.Rate(3))

        assertEquals(true, h.store.queued().single().tooFast)
        assertEquals("card y1", h.shown())
    }

    @Test
    fun fr18_againBringsTheCardBackAtTheEndOfItsPhaseAtMostThreeTimes() = runTest {
        val h = harness()
        h.open()
        val shown = mutableListOf<String>()
        val totals = mutableListOf<Int?>()

        fun note() {
            shown += h.card.card.id
            totals += h.controller.header.value?.total
        }

        note()
        h.rateAgain()
        assertEquals("lesson X AfterCard", h.shown())
        h.send(SessionAction.CloseLesson)
        note()
        h.answerRight()
        note()
        h.answerRight()
        note()
        h.rateAgain()
        h.send(SessionAction.CloseLesson)
        note()
        h.rateAgain()
        totals += h.controller.header.value?.total
        h.send(SessionAction.CloseLesson)

        assertEquals(listOf("x1", "y1", "x2", "x1", "x1"), shown)
        assertEquals("lesson L NewLesson", h.shown())
        assertEquals<List<Int?>>(List(6) { 5 }, totals)
    }

    @Test
    fun fr18_aWrongAnswerOpensTheLessonBehindIt() = runTest {
        val h = harness()
        h.open()

        h.rateAgain()
        val detour = assertIs<SessionState.Lesson>(h.state)
        assertEquals("X", detour.lesson.id)
        assertEquals(LessonPurpose.AfterCard("x1"), detour.purpose)
        h.send(SessionAction.CloseLesson)
        assertEquals("card y1", h.shown())

        now = t0
        val choice = harness()
        choice.settleReviewsAndReadLesson()
        choice.after(5.seconds, SessionAction.Pick("gRPC"))
        assertEquals(false, assertIs<CardStep.Graded>(choice.card.step).correct)
        choice.send(SessionAction.Continue)
        val lesson = assertIs<SessionState.Lesson>(choice.state)
        assertEquals("L", lesson.lesson.id)
        assertEquals(LessonPurpose.AfterCard(l2), lesson.purpose)
    }

    @Test
    fun fr18_theLessonCanBeOpenedOnlyAfterAnswering() = runTest {
        val h = harness()
        h.open()
        val shown = h.state

        h.send(SessionAction.ShowLesson)
        assertEquals(shown, h.state)

        h.send(SessionAction.Type("retrieval"))
        h.after(5.seconds, SessionAction.Reveal)
        val revealed = h.state
        h.send(SessionAction.ShowLesson)
        val lesson = assertIs<SessionState.Lesson>(h.state)
        assertEquals(LessonInfo("X", "Lesson X", "text", "Body X", null), lesson.lesson)
        h.after(30.seconds, SessionAction.CloseLesson)

        assertEquals(revealed, h.state)
        assertEquals("retrieval", assertIs<CardStep.Revealed>(h.card.step).typed)
        assertEquals(emptyList(), h.store.queued())
    }

    @Test
    fun fr18_theNewLessonIsReadBeforeItsCards() = runTest {
        val h = harness()
        h.open()
        repeat(3) { h.answerRight() }
        val lesson = h.state
        assertEquals("lesson L NewLesson", h.shown())

        h.send(SessionAction.Rate(3), SessionAction.Pick("stdio"))
        assertEquals(lesson, h.state)
        assertEquals(3, h.store.queued().size)

        now = Instant.parse("2026-12-01T06:05:00Z")
        h.send(SessionAction.LessonRead)

        assertEquals(now.toEpochMilliseconds(), h.storedPlan().lessonReadAtMs)
        assertEquals("card $l2", h.shown())
    }

    @Test
    fun fr18_progressShowsCardsDoneAndTodaysReviewsAgainstTheLimit() = runTest {
        val zCards = (1..5).map { StoredCard("z$it", "Z", "recall", "P", "A", null, null, newFsrs, at(20 + it), at(20 + it)) }
        val h = harness(lessons = standardLessons + lesson("Z", 3, 9), cards = standardCards + zCards)
        for (c in zCards) h.store.recordReview(c.id, 4, Instant.parse("2026-12-01T05:00:00Z"), durationMs = 4000)

        h.open()
        assertEquals(SessionHeader(0, 5, Phase.REVIEWS, 5, 20), h.controller.header.value)

        h.answerRight()
        assertEquals(SessionHeader(1, 5, Phase.REVIEWS, 6, 20), h.controller.header.value)
    }

    @Test
    fun fr18_completionSticksForTheDay() = runTest {
        val h = harness()
        h.open()
        repeat(3) { h.answerRight() }
        h.send(SessionAction.LessonRead)
        h.answerRight() // l2
        now = Instant.parse("2026-12-01T06:00:55Z")
        h.answerRight() // l1, rated at 06:01:00
        assertEquals(SessionState.Complete(nothingToLearn = false), h.state)
        assertEquals(Instant.parse("2026-12-01T06:01:00Z").toEpochMilliseconds(), h.storedPlan().completedAtMs)

        val x2Review = h.store.queued().first { it.cardId == "x2" }
        h.store.markRejected(x2Review.id, "422 validation")
        val w = recall("w", "Y", reviewFsrs("2026-12-01T05:50:00Z"), 30)
        h.store.replaceContent(topics, standardLessons, standardCards + w, history, maxReviews = 20)
        h.open()

        assertEquals(true, assertNotNull(h.controller.progressToday()).isComplete)
        assertTrue("w" !in h.storedPlan().reviewCardIds)
        assertEquals(SessionState.Complete(nothingToLearn = false), h.state)
    }

    @Test
    fun fr18_aLessonRemovedBySyncIsSkipped() = runTest {
        val h = harness()
        h.open()
        repeat(3) { h.answerRight() }
        assertEquals("lesson L NewLesson", h.shown())

        h.store.replaceContent(topics, listOf(lessonX, lessonY), listOf(x1, x2, y1), history, maxReviews = 20)
        h.open()

        assertEquals(SessionState.Complete(nothingToLearn = false), h.state)
        assertEquals(true, assertNotNull(h.controller.progressToday()).isComplete)
        assertTrue(h.store.queued().none { it.cardId == "l1" || it.cardId == l2 })
    }

    @Test
    fun fr18_extendingThePlanKeepsItsOwnLesson() = runTest {
        val stored = SessionPlan("2026-12-01", t0.toEpochMilliseconds(), listOf("x1", "x2", "y1"), "L", listOf("l1", l2))
        val l3 = recall("l3", "L", newFsrs, 9)

        val same = harness(cards = standardCards + l3)
        same.store.putMeta(SessionPlan.META_KEY, stored.encode())
        same.open()
        assertEquals(listOf("l1", l2, "l3"), same.storedPlan().lessonCardIds)

        val m1 = recall("m1", "M", newFsrs, 10)
        val other = harness(
            lessons = listOf(lessonX, lessonY, lessonL.copy(status = LessonStatus.ARCHIVED), lesson("M", 3, 9)),
            cards = standardCards + m1,
        )
        other.store.putMeta(SessionPlan.META_KEY, stored.encode())
        other.open()
        val plan = other.storedPlan()
        assertEquals("L", plan.lessonId)
        assertEquals(listOf("l1", l2), plan.lessonCardIds)
        assertTrue("m1" !in plan.reviewCardIds)
    }

    @Test
    fun fr18_nothingToLearnAndNoSessionYet() = runTest {
        val h = harness(empty = true)

        assertNull(h.controller.progressToday())
        h.open()

        assertEquals(SessionState.Complete(nothingToLearn = true), h.state)
        assertEquals(true, assertNotNull(h.controller.progressToday()).isComplete)
    }

    @Test
    fun fr18_aSessionResumesWhereTheAnswersSay() = runTest {
        val h = harness()
        h.open()
        val startedAt = h.storedPlan().startedAtMs
        h.answerRight() // x1
        h.rateAgain() // y1
        h.send(SessionAction.CloseLesson)

        h.controller = h.newController()
        h.open()
        assertEquals("card x2", h.shown())
        h.answerRight()
        assertEquals("card y1", h.shown())
        assertEquals(startedAt, h.storedPlan().startedAtMs)
        h.answerRight()
        h.send(SessionAction.LessonRead)

        h.controller = h.newController()
        h.open()
        assertEquals("card $l2", h.shown())
    }

    @Test
    fun fr18_aNewDayGetsANewPlan() = runTest {
        val h = harness()
        h.open()
        assertEquals("2026-12-01", h.storedPlan().date)

        now = Instant.parse("2026-12-02T06:00:00Z")
        h.open()

        val plan = h.storedPlan()
        val build = SessionBuilder.build(h.store.snapshot(), now, vilnius, 20)
        assertEquals("2026-12-02", plan.date)
        assertEquals(now.toEpochMilliseconds(), plan.startedAtMs)
        assertEquals(build.reviews, plan.reviewCardIds)
        assertEquals(build.newLesson?.lessonId, plan.lessonId)
        assertEquals(build.newLesson?.cardIds, plan.lessonCardIds)

        h.store.putMeta(SessionPlan.META_KEY, "{not a plan")
        now += 1.hours
        h.open()
        assertEquals(now.toEpochMilliseconds(), h.storedPlan().startedAtMs)
        assertEquals(build.reviews, h.storedPlan().reviewCardIds)
    }

    @Test
    fun fr18_contentThatArrivesLaterJoinsTodaysPlan() = runTest {
        val h = harness(empty = true)
        h.open()
        assertEquals(SessionState.Complete(nothingToLearn = true), h.state)

        h.store.replaceContent(topics, standardLessons, standardCards, history, maxReviews = 20)
        h.open()
        val plan = h.storedPlan()
        assertEquals(listOf("x1", "x2", "y1"), plan.reviewCardIds)
        assertEquals("L", plan.lessonId)
        assertEquals("card x1", h.shown())
        assertEquals(false, assertNotNull(h.controller.progressToday()).isComplete)

        h.answerRight()
        h.open()
        assertTrue("x1" in h.storedPlan().reviewCardIds)
        assertEquals("card y1", h.shown())
    }

    @Test
    fun fr18_aCardRemovedBySyncIsSkipped() = runTest {
        val h = harness()
        h.open()
        h.after(5.seconds, SessionAction.Reveal)

        h.store.replaceContent(topics, standardLessons, standardCards - x1, history, maxReviews = 20)
        h.send(SessionAction.Rate(3))

        assertEquals(emptyList(), h.store.queued())
        assertEquals(0, recorded)
        assertEquals("card x2", h.shown()) // lesson X's first held card now leads the round-robin
        assertNull(h.card.error)
        assertEquals(1, assertNotNull(h.controller.progressToday()).reviewsSettled)
    }

    @Test
    fun fr18_aFailedWriteKeepsTheCard() = runTest {
        val h = harness()
        h.open()
        h.after(5.seconds, SessionAction.Reveal)
        val revealed = h.card

        h.driver.close()
        h.send(SessionAction.Rate(3))

        assertEquals(revealed.copy(error = Strings.sessionSaveFailed), h.state)
        assertEquals(false, h.card.busy)
        assertEquals(0, recorded)
    }

    @Test
    fun fr18_homeSummaryFollowsThePlan() = runTest {
        val h = harness()
        h.controller.refreshSummary()
        advanceUntilIdle()
        assertEquals(
            SessionSummary.NotStarted(3, "Lesson L"),
            h.controller.summary.value,
        )

        h.open()
        h.answerRight()
        assertEquals(SessionSummary.InProgress(1, 5), h.controller.summary.value)
    }

    @Test
    fun fr18_progressTodayStampsCompletionForTheGate() = runTest {
        val h = harness(lessons = listOf(lessonX, lessonY), cards = listOf(x1, x2, y1))
        h.open()
        // Answered through the store only (as rows pulled from another device would be).
        for (id in listOf("x1", "x2", "y1")) h.store.recordReview(id, 3, t0 + 1.seconds, durationMs = 4000)
        now = t0 + 2.seconds

        assertEquals(true, assertNotNull(h.controller.progressToday()).isComplete)
        assertEquals(now.toEpochMilliseconds(), h.storedPlan().completedAtMs)

        h.store.markRejected(h.store.queued().first().id, "422 validation")
        assertEquals(true, assertNotNull(h.controller.progressToday()).isComplete)
    }

    @Test
    fun fr18_aFailedOpenOffersRetry() = runTest {
        val h = harness()
        h.driver.failQueries = true

        h.open()
        assertEquals(SessionState.Failed(Strings.sessionLoadFailed), h.state)

        h.driver.failQueries = false
        h.open()
        assertEquals("card x1", h.shown())
    }

    @Test
    fun fr18_aFailureAfterTheWriteNeverLeavesTheCardBusy() = runTest {
        val h = harness()
        h.open()
        h.after(5.seconds, SessionAction.Reveal)
        afterRecord = { h.driver.failQueries = true }

        h.send(SessionAction.Rate(3))

        assertEquals(SessionState.Failed(Strings.sessionLoadFailed), h.state)
        assertEquals(1, recorded)
        afterRecord = {}
        h.driver.failQueries = false
        h.open()
        assertEquals("card y1", h.shown()) // the stored answer counts; nothing is asked twice
        assertEquals(1, h.store.queued().size)
    }

    @Test
    fun fr18_anArgumentErrorForAHeldCardIsAFailedWrite() = runTest {
        val h = harness()
        h.open()
        h.after(5.seconds, SessionAction.Reveal)
        val revealed = h.card
        h.driver.rejectReviewInsert = true

        h.send(SessionAction.Rate(3))

        assertEquals(revealed.copy(error = Strings.sessionSaveFailed), h.state)
        assertEquals(0, recorded)
    }

    @Test
    fun fr18_aWrongChoiceStaysOnScreenWhenReopened() = runTest {
        val h = harness()
        h.settleReviewsAndReadLesson()
        h.after(5.seconds, SessionAction.Pick("gRPC"))
        val graded = h.state

        h.open()
        assertEquals(graded, h.state)

        h.send(SessionAction.Continue)
        assertEquals(LessonPurpose.AfterCard(l2), assertIs<SessionState.Lesson>(h.state).purpose)
    }
}
