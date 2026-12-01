package lt.ekdev.learnunlock.domain.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.domain.session.SessionEffect.RecordReview
import lt.ekdev.learnunlock.domain.session.SessionEffect.RequestGrade
import lt.ekdev.learnunlock.domain.session.SessionEvent.Check
import lt.ekdev.learnunlock.domain.session.SessionEvent.CloseLesson
import lt.ekdev.learnunlock.domain.session.SessionEvent.GradeArrived
import lt.ekdev.learnunlock.domain.session.SessionEvent.Heard
import lt.ekdev.learnunlock.domain.session.SessionEvent.Next
import lt.ekdev.learnunlock.domain.session.SessionEvent.Pick
import lt.ekdev.learnunlock.domain.session.SessionEvent.Rate
import lt.ekdev.learnunlock.domain.session.SessionEvent.RateMyself
import lt.ekdev.learnunlock.domain.session.SessionEvent.Recorded
import lt.ekdev.learnunlock.domain.session.SessionEvent.Reveal
import lt.ekdev.learnunlock.domain.session.SessionEvent.ShowLesson
import lt.ekdev.learnunlock.domain.session.SessionEvent.Type
import lt.ekdev.learnunlock.grading.Grade
import lt.ekdev.learnunlock.grading.GradeOutcome

/** FR-15: the explain card's steps in the pure session machine. */
class ExplainMachineTest {

    private val t0 = Instant.parse("2026-12-01T06:00:00Z")
    private val lessonX = LessonInfo("X", "Lesson X", "text", "# X", null)
    private val e1 = CardInfo(
        "e1", "X", "Explain RAG.", "Retrieve documents; add them to the prompt; generate.", "See lesson X", CardKind.Explain,
    )
    private val r = "3f2b8c1e-4d5a-4b6c-8d7e-9f0a1b2c3d4e"
    private val grade = Grade(2, 3, listOf("Documents go into the prompt"), "Mostly right.")

    private fun shown(): SessionState.Card =
        assertIs<SessionState.Card>(SessionMachine.reduce(SessionState.Loading, Next(Resolved.ACard(e1, Phase.REVIEWS), false, t0)).first)

    private fun SessionState.on(event: SessionEvent) = SessionMachine.reduce(this, event)
    private fun SessionState.then(event: SessionEvent) = on(event).first

    @Test
    fun fr15_anExplainCardStartsAnswering() {
        assertEquals(CardStep.Answering("", spoken = false), shown().step)
    }

    @Test
    fun fr15_checkAsksForAGradeAndTheTapIsRecorded() {
        val typed = shown().then(Type("Retrieval then generation"))
        val (grading, effects) = typed.on(Check(t0 + 20.seconds, r))

        assertEquals(CardStep.Grading("Retrieval then generation", false, t0 + 20.seconds, r), (grading as SessionState.Card).step)
        assertEquals(listOf(RequestGrade(r, "e1", "Retrieval then generation", ANSWER_MODE_TYPED)), effects)

        val result = grading.then(GradeArrived(r, GradeOutcome.Graded(grade)))
        val step = assertIs<CardStep.ExplainResult>((result as SessionState.Card).step)
        assertEquals(grade, step.grade)
        assertEquals(true, step.asked)

        val (busy, record) = result.on(Rate(1, t0 + 40.seconds))
        assertEquals(
            listOf(RecordReview("e1", 1, t0 + 40.seconds, 20_000, ANSWER_MODE_TYPED, "Retrieval then generation", id = r)),
            record,
        )
        assertEquals(SessionState.Lesson(lessonX, LessonPurpose.AfterCard("e1")), busy.then(Recorded(lessonX, t0 + 40.seconds)))
    }

    @Test
    fun fr15_ratingsBeforeTheResultAreIgnored() {
        val card = shown()
        assertEquals(card to emptyList(), card.on(Rate(3, t0 + 1.seconds)))
        assertEquals(card to emptyList(), card.on(Reveal(t0 + 1.seconds)))
        assertEquals(card to emptyList(), card.on(Pick("x", t0 + 1.seconds)))

        val grading = card.then(Type("x")).then(Check(t0 + 2.seconds, r))
        assertEquals(grading to emptyList(), grading.on(Check(t0 + 3.seconds, "other")))
        assertEquals(grading to emptyList(), grading.on(Rate(3, t0 + 4.seconds)))
        assertEquals(grading to emptyList(), grading.on(Type("changed")))
        assertEquals(grading to emptyList(), grading.on(ShowLesson(lessonX)))
    }

    @Test
    fun fr15_aGradeForAnotherAnswerIsIgnored() {
        val grading = shown().then(Type("x")).then(Check(t0 + 2.seconds, r))

        assertEquals(grading to emptyList(), grading.on(GradeArrived("other", GradeOutcome.Graded(grade))))
    }

    @Test
    fun fr15_rateMyselfStopsWaiting() {
        val grading = shown().then(Type("x")).then(Check(t0 + 2.seconds, r))

        val result = grading.then(RateMyself)
        val step = assertIs<CardStep.ExplainResult>((result as SessionState.Card).step)
        assertNull(step.grade)
        assertEquals(true, step.asked)
        assertEquals(result to emptyList(), result.on(GradeArrived(r, GradeOutcome.Graded(Grade(3, 4, emptyList(), "Great.")))))

        val record = result.on(Rate(4, t0 + 9.seconds)).second.single()
        assertEquals(r, assertIs<RecordReview>(record).id)
    }

    @Test
    fun fr15_unavailableShowsTheResultWithoutAGrade() {
        val result = shown().then(Type("Retrieval")).then(Check(t0 + 2.seconds, r)).then(GradeArrived(r, GradeOutcome.Unavailable))

        val step = assertIs<CardStep.ExplainResult>((result as SessionState.Card).step)
        assertNull(step.grade)
        assertEquals(true, step.asked)
    }

    @Test
    fun fr15_aBlankExplanationAsksForNoGrade() {
        val (result, effects) = shown().then(Type("   ")).on(Check(t0 + 2.seconds, r))

        assertEquals(emptyList(), effects)
        val step = assertIs<CardStep.ExplainResult>((result as SessionState.Card).step)
        assertNull(step.grade)
        assertEquals(false, step.asked)
        val record = assertIs<RecordReview>(result.on(Rate(3, t0 + 5.seconds)).second.single())
        assertNull(record.answerText)
        assertEquals(r, record.id)
    }

    @Test
    fun fr15_spokenTextIsAppendedAndMarksTheAnswerSpoken() {
        val heard = shown().then(Heard("retrieval")).then(Heard("then generation"))
        assertEquals(CardStep.Answering("retrieval then generation", spoken = true), (heard as SessionState.Card).step)
        val blank = shown().then(Heard("   "))
        assertEquals(CardStep.Answering("", spoken = false), (blank as SessionState.Card).step)

        val edited = heard.then(Type("retrieval then generation!"))
        assertEquals(CardStep.Answering("retrieval then generation!", spoken = true), (edited as SessionState.Card).step)
        val effect = edited.on(Check(t0 + 2.seconds, r)).second.single()
        assertEquals(RequestGrade(r, "e1", "retrieval then generation!", ANSWER_MODE_SPOKEN), effect)
    }

    @Test
    fun fr15_theLessonCanBeReadOnTheResult() {
        val result = shown().then(Type("x")).then(Check(t0 + 2.seconds, r)).then(GradeArrived(r, GradeOutcome.Graded(grade)))

        val lesson = result.then(ShowLesson(lessonX))
        assertEquals(SessionState.Lesson(lessonX, LessonPurpose.FromCard(result as SessionState.Card)), lesson)
        assertEquals(result to emptyList(), lesson.on(CloseLesson(t0 + 9.seconds)))
    }

    @Test
    fun fr15_appendHeard() {
        assertEquals("retrieval", appendHeard("", "retrieval"))
        assertEquals("retrieval then generation", appendHeard("retrieval ", " then generation "))
        assertEquals("a", appendHeard("a", "   "))
    }
}
