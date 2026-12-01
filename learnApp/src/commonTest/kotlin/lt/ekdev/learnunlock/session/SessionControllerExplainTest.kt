package lt.ekdev.learnunlock.session

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.domain.blocker.GateRules
import lt.ekdev.learnunlock.domain.session.CardKind
import lt.ekdev.learnunlock.domain.session.CardStep
import lt.ekdev.learnunlock.domain.session.LessonPurpose
import lt.ekdev.learnunlock.domain.session.SessionState
import lt.ekdev.learnunlock.domain.session.SnapshotReview
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.domain.settings.Credentials
import lt.ekdev.learnunlock.grading.ApiExplainGrader
import lt.ekdev.learnunlock.grading.Grade
import lt.ekdev.learnunlock.grading.GradeOutcome
import lt.ekdev.learnunlock.testing.ExplainStore
import lt.ekdev.learnunlock.testing.FakeExplainGrader
import lt.ekdev.learnunlock.testing.SessionDriver
import lt.ekdev.learnunlock.testing.TestClock
import lt.ekdev.learnunlock.testing.explainStore
import lt.ekdev.learnunlock.speech.explainCheckActions
import lt.ekdev.learnunlock.sync.FakeCredentialStore

/** FR-15: explain-back cards in the session controller, on the explain store. */
class SessionControllerExplainTest {

    private val uuidV4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
    private val graded = Grade(2, 3, listOf("Documents go into the prompt"), "Mostly right.")

    private inner class H(val scope: TestScope, val store: LocalStore, val grader: FakeExplainGrader) {
        val clock = TestClock(ExplainStore.now)
        var recorded = 0
        val driver = SessionDriver(scope, store, clock, onRecorded = { recorded++ }, grader = grader)

        val state: SessionState get() = driver.state
        val card: SessionState.Card get() = assertIs<SessionState.Card>(state, "expected a card, was $state")
        val step: CardStep get() = card.step

        fun send(action: SessionAction) = driver.send(action)
        fun at(seconds: Int, action: SessionAction) {
            clock.now = ExplainStore.now + seconds.seconds
            send(action)
        }
    }

    private suspend fun TestScope.harness(grader: FakeExplainGrader = FakeExplainGrader()): H {
        val h = H(this, explainStore(), grader)
        h.driver.open()
        return h
    }

    @Test
    fun fr15_explainCardsAreShownAsExplainCards() = runTest {
        val h = harness()

        assertEquals(ExplainStore.E1, h.card.card.id)
        assertEquals(CardKind.Explain, h.card.card.kind)
        assertEquals(CardStep.Answering("", spoken = false), h.step)
    }

    @Test
    fun fr15_aGradedExplanationIsRecordedWithTheTappedRating() = runTest {
        val h = harness()
        val grader = h.grader

        h.send(SessionAction.Type("Retrieval then generation"))
        h.at(20, SessionAction.Check)

        val call = grader.calls.single()
        assertEquals(ExplainStore.E1, call.cardId)
        assertEquals("Retrieval then generation", call.text)
        assertEquals("typed", call.mode)
        assertTrue(uuidV4.matches(call.reviewId))
        assertEquals(CardStep.Grading("Retrieval then generation", false, ExplainStore.now + 20.seconds, call.reviewId), h.step)
        grader.answer(call.reviewId, GradeOutcome.Graded(graded))
        h.send(SessionAction.Type("ignored while showing the result"))
        val result = assertIs<CardStep.ExplainResult>(h.step)
        assertEquals(graded, result.grade)
        assertEquals(3, result.grade?.suggestedRating)
        assertEquals("Retrieve documents; add them to the prompt; generate.", h.card.card.answer)

        h.at(40, SessionAction.Rate(3))

        val r = h.store.queued().single()
        assertEquals(call.reviewId, r.id)
        assertEquals(3, r.rating)
        assertEquals(ExplainStore.now + 40.seconds, r.reviewedAt)
        assertEquals(20_000L, r.durationMs)
        assertEquals("typed", r.answerMode)
        assertEquals("Retrieval then generation", r.answerText)
        assertEquals(1, h.recorded)
        assertIs<SessionState.Complete>(h.state)
    }

    @Test
    fun fr15_edgarsTapWinsOverTheSuggestion() = runTest {
        val h = harness(FakeExplainGrader { GradeOutcome.Graded(Grade(2, 3, emptyList(), "ok")) })

        h.send(SessionAction.Type("x"))
        h.at(20, SessionAction.Check)
        h.at(30, SessionAction.Rate(1))

        assertEquals(1, h.store.queued().single().rating)
        val lesson = assertIs<SessionState.Lesson>(h.state)
        assertEquals("X", lesson.lesson.id)
        assertEquals(LessonPurpose.AfterCard(ExplainStore.E1), lesson.purpose)
    }

    @Test
    fun fr15_spokenTextMarksTheAnswerSpoken() = runTest {
        val h = harness(FakeExplainGrader { GradeOutcome.Graded(graded) })

        h.send(SessionAction.Heard("retrieval"))
        h.send(SessionAction.Heard("then generation"))
        assertEquals(CardStep.Answering("retrieval then generation", spoken = true), h.step)
        h.send(SessionAction.Type("retrieval then generation!"))
        h.at(20, SessionAction.Check)
        h.at(30, SessionAction.Rate(3))

        assertEquals("spoken", h.grader.calls.single().mode)
        val r = h.store.queued().single()
        assertEquals("spoken", r.answerMode)
        assertEquals("retrieval then generation!", r.answerText)

        val typedOnly = harness(FakeExplainGrader { GradeOutcome.Graded(graded) })
        typedOnly.send(SessionAction.Type("retrieval"))
        typedOnly.at(20, SessionAction.Check)
        typedOnly.at(30, SessionAction.Rate(3))
        assertEquals("typed", typedOnly.store.queued().single().answerMode)
    }

    @Test
    fun fr15_noGradeFallsBackToSelfRating() = runTest {
        val h = harness(FakeExplainGrader { GradeOutcome.Unavailable })

        h.send(SessionAction.Type("Retrieval"))
        h.at(20, SessionAction.Check)

        val result = assertIs<CardStep.ExplainResult>(h.step)
        assertNull(result.grade)
        assertTrue(result.asked) // the screen shows Strings.explainGradeUnavailable
        h.at(30, SessionAction.Rate(2))
        val r = h.store.queued().single()
        assertEquals(h.grader.calls.single().reviewId, r.id)
        assertEquals(2, r.rating)
        assertEquals("typed", r.answerMode)
    }

    @Test
    fun fr15_aBlankExplanationAsksForNoGrade() = runTest {
        val h = harness()

        h.send(SessionAction.Type("   "))
        h.at(20, SessionAction.Check)

        assertEquals(emptyList(), h.grader.calls)
        val result = assertIs<CardStep.ExplainResult>(h.step)
        assertNull(result.grade)
        assertFalse(result.asked)
        h.at(30, SessionAction.Rate(3))
        val r = h.store.queued().single()
        assertTrue(uuidV4.matches(r.id))
        assertEquals(3, r.rating)
        assertNull(r.answerText)
        val snapshot = SnapshotReview(r.id, r.cardId, r.reviewedAt, r.syncState, r.rating, r.tooFast, r.answerMode, r.answerText != null)
        assertFalse(GateRules.isRealAnswer(snapshot))
    }

    @Test
    fun fr15_ratingsBeforeTheResultAreIgnored() = runTest {
        val h = harness()

        h.at(5, SessionAction.Rate(3))
        h.send(SessionAction.Type("x"))
        h.at(10, SessionAction.Check)
        h.at(11, SessionAction.Check)
        h.at(12, SessionAction.Rate(3))

        assertEquals(emptyList(), h.store.queued())
        assertIs<CardStep.Grading>(h.step)
        assertEquals(1, h.grader.calls.size)
        h.grader.answerAll()
    }

    @Test
    fun fr15_rateMyselfStopsWaiting() = runTest {
        val h = harness()

        h.send(SessionAction.Type("x"))
        h.at(10, SessionAction.Check)
        val id = h.grader.calls.single().reviewId
        h.send(SessionAction.RateMyself)

        val result = assertIs<CardStep.ExplainResult>(h.step)
        assertNull(result.grade)
        assertTrue(result.asked)
        val before = h.state
        h.grader.answer(id, GradeOutcome.Graded(Grade(3, 4, emptyList(), "Great.")))
        h.driver.send(SessionAction.Type("ignored on a result"))
        assertEquals(before, h.state)

        h.at(20, SessionAction.Rate(4))
        val r = h.store.queued().single()
        assertEquals(id, r.id)
        assertEquals(4, r.rating)
    }

    @Test
    fun fr15_theLessonCanBeReadOnTheResult() = runTest {
        val h = harness(FakeExplainGrader { GradeOutcome.Graded(graded) })

        h.send(SessionAction.Type("x"))
        h.at(10, SessionAction.Check)
        val result = h.state
        h.send(SessionAction.ShowLesson)

        val lesson = assertIs<SessionState.Lesson>(h.state)
        assertEquals("X", lesson.lesson.id)
        h.send(SessionAction.CloseLesson)
        assertEquals(result, h.state)
        assertEquals(emptyList(), h.store.queued())
    }

    @Test
    fun fr15_reopeningDuringAPendingGradeStartsTheCardAgain() = runTest {
        val h = harness()
        val shared = h.grader

        h.send(SessionAction.Type("Retrieval"))
        h.at(10, SessionAction.Check)
        val firstId = shared.calls.single().reviewId
        assertIs<CardStep.Grading>(h.step)

        // The reopened app: a new controller on the same store and the same grader.
        val second = SessionDriver(this, h.store, h.clock, grader = shared)
        second.open()
        val card = assertIs<SessionState.Card>(second.state)
        assertEquals(ExplainStore.E1, card.card.id)
        assertEquals(CardStep.Answering("", spoken = false), card.step)
        assertEquals(emptyList(), h.store.queued())

        second.send(SessionAction.Type("Retrieval again"))
        second.send(SessionAction.Check)
        val secondId = shared.calls.last().reviewId
        assertNotEquals(firstId, secondId)
        val waiting = assertIs<SessionState.Card>(second.state)
        assertEquals(secondId, assertIs<CardStep.Grading>(waiting.step).reviewId)

        // The first answer's late grade: the second card keeps waiting for its own.
        shared.answer(firstId, GradeOutcome.Graded(graded))
        second.send(SessionAction.Type("ignored while grading"))
        assertEquals(waiting, second.state)
        assertEquals(graded, assertIs<CardStep.ExplainResult>(h.step).grade) // the first controller got its own
        assertEquals(emptyList(), h.store.queued())

        shared.answer(secondId, GradeOutcome.Unavailable)
        second.send(SessionAction.Type(""))
        assertIs<CardStep.ExplainResult>((second.state as SessionState.Card).step)
    }

    @Test
    fun fr15_aLateGradeOfAnEarlierAnswerIsIgnored() = runTest {
        // A grader that finishes even when its request is cancelled: only the id check stops its grade.
        val h = harness(FakeExplainGrader(ignoreCancel = true))

        h.send(SessionAction.Type("first"))
        h.at(10, SessionAction.Check)
        val firstId = h.grader.calls.single().reviewId
        h.send(SessionAction.RateMyself)
        h.at(15, SessionAction.Rate(1))
        assertIs<SessionState.Lesson>(h.state)
        h.send(SessionAction.CloseLesson)
        h.send(SessionAction.Type("second"))
        h.at(30, SessionAction.Check)
        val secondId = h.grader.calls.last().reviewId
        val waiting = h.state

        h.grader.answer(firstId, GradeOutcome.Graded(graded))
        h.send(SessionAction.Type("ignored while grading"))

        assertEquals(secondId, assertIs<CardStep.Grading>(assertIs<SessionState.Card>(h.state).step).reviewId)
        assertEquals(waiting, h.state)
        h.grader.answerAll()
    }

    @Test
    fun fr15_rateMyselfStopsPolling() = runTest {
        val gets = mutableListOf<Long>()
        val config = MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { request ->
                val id = request.url.encodedPath.substringAfterLast('/')
                if (request.method == HttpMethod.Get) gets += testScheduler.currentTime
                val body = if (request.method == HttpMethod.Post) {
                    request.body.toByteArray().decodeToString().substringAfter("\"review_id\":\"").substringBefore('"')
                } else {
                    id
                }
                respond(
                    """{"review_id":"$body","card_id":"e1","status":"pending"}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            }
        }
        val grader = ApiExplainGrader(LearnApi(MockEngine(config)), FakeCredentialStore(Credentials("http://pc.tail1234.ts.net:8000", "T")))
        val store = explainStore()
        val clock = TestClock(ExplainStore.now)
        val driver = SessionDriver(this, store, clock, grader = grader)
        driver.open()
        driver.send(SessionAction.Type("x"))
        driver.controller.send(SessionAction.Check)
        testScheduler.advanceTimeBy(3_500)
        testScheduler.runCurrent()
        val before = gets.size
        assertTrue(before >= 3, "polled $before times")

        driver.controller.send(SessionAction.RateMyself)
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(30_000)
        testScheduler.runCurrent()

        assertEquals(before, gets.size, "no GET after Rate myself")
        assertIs<CardStep.ExplainResult>((driver.state as SessionState.Card).step)
    }

    @Test
    fun fr15_checkWhileListeningKeepsWhatWasSaid() = runTest {
        val h = harness(FakeExplainGrader { GradeOutcome.Unavailable })

        h.send(SessionAction.Heard("retrieval"))
        for (action in explainCheckActions(listening = true, partial = "then generation")) h.send(action)

        assertEquals("retrieval then generation", h.grader.calls.single().text)
        assertEquals("spoken", h.grader.calls.single().mode)
    }
}
