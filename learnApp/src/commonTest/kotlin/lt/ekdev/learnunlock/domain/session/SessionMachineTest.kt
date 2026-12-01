package lt.ekdev.learnunlock.domain.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.domain.session.SessionEffect.RecordReview
import lt.ekdev.learnunlock.domain.session.SessionEvent.CloseLesson
import lt.ekdev.learnunlock.domain.session.SessionEvent.Continue
import lt.ekdev.learnunlock.domain.session.SessionEvent.LessonRead
import lt.ekdev.learnunlock.domain.session.SessionEvent.Next
import lt.ekdev.learnunlock.domain.session.SessionEvent.Pick
import lt.ekdev.learnunlock.domain.session.SessionEvent.Rate
import lt.ekdev.learnunlock.domain.session.SessionEvent.Recorded
import lt.ekdev.learnunlock.domain.session.SessionEvent.Reveal
import lt.ekdev.learnunlock.domain.session.SessionEvent.ShowLesson
import lt.ekdev.learnunlock.domain.session.SessionEvent.Type
import lt.ekdev.learnunlock.domain.media.LessonMedia
import lt.ekdev.learnunlock.domain.media.PlayerSample
import lt.ekdev.learnunlock.domain.media.UnavailableReason
import lt.ekdev.learnunlock.domain.media.VideoWatch
import lt.ekdev.learnunlock.domain.media.WatchProgress
import lt.ekdev.learnunlock.domain.media.YouTubeClip
import lt.ekdev.learnunlock.text.Strings

/** FR-18: the session's pure state machine, driven with explicit times. */
class SessionMachineTest {

    private val t0 = Instant.parse("2026-12-01T06:00:00Z")
    private val lessonX = LessonInfo("X", "Lesson X", "text", "# X", null)
    private val recall = CardInfo("x1", "X", "What does RAG stand for?", "Retrieval-augmented generation", "See lesson X", CardKind.Recall)
    private val choice = CardInfo("l2", "X", "Transport?", "stdio", null, CardKind.Choice(listOf("HTTP+SSE", "stdio", "gRPC")))

    private fun shown(card: CardInfo, at: Instant = t0): SessionState.Card =
        assertIs<SessionState.Card>(SessionMachine.reduce(SessionState.Loading, Next(Resolved.ACard(card, Phase.REVIEWS), false, at)).first)

    private fun SessionState.on(event: SessionEvent) = SessionMachine.reduce(this, event)

    @Test
    fun fr18_nextShowsCardsLessonsAndComplete() {
        val card = shown(recall)
        assertEquals(CardStep.Prompt(""), card.step)
        assertEquals(t0, card.shownAt)
        assertEquals(CardStep.Choosing, shown(choice).step)

        val lesson = SessionState.Loading.on(Next(Resolved.ALesson(lessonX), false, t0)).first
        assertEquals(SessionState.Lesson(lessonX, LessonPurpose.NewLesson), lesson)
        assertEquals(SessionState.Complete(nothingToLearn = true), card.on(Next(null, true, t0)).first)
    }

    @Test
    fun fr18_noRatingBeforeTheAnswerIsShown() {
        val card = shown(recall)

        assertEquals(card to emptyList(), card.on(Rate(3, t0 + 1.seconds)))

        val revealed = assertIs<SessionState.Card>(card.on(Reveal(t0 + 5.seconds)).first)
        assertEquals(CardStep.Revealed("", t0 + 5.seconds), revealed.step)
        assertEquals(revealed to emptyList(), revealed.on(Reveal(t0 + 9.seconds)))
    }

    @Test
    fun fr18_recallRecordsTypedTextAndDuration() {
        val revealed = shown(recall)
            .on(Type("retrieval augmented")).first
            .on(Reveal(t0 + 5250.milliseconds)).first

        val (busy, effects) = revealed.on(Rate(3, t0 + 9.seconds))

        assertEquals(
            listOf(RecordReview("x1", 3, t0 + 9.seconds, 5250, ANSWER_MODE_TYPED, "retrieval augmented")),
            effects,
        )
        assertEquals(true, assertIs<SessionState.Card>(busy).busy)
        assertEquals(busy to listOf(SessionEffect.RequestNext), busy.on(Recorded(lessonX, t0 + 9.seconds)))
    }

    @Test
    fun fr18_answerTextAndDurationAreMadeSafeToSend() {
        val revealed = shown(recall).on(Reveal(t0 + 25.hours)).first

        val effect = revealed.on(Rate(2, t0 + 25.hours + 1.seconds)).second.single() as RecordReview

        assertEquals(ANSWER_MODE_TYPED, effect.answerMode)
        assertEquals(null, effect.answerText)
        assertEquals(86_400_000L, effect.durationMs)
    }

    @Test
    fun fr18_busyAndGradedCardsIgnoreAnswers() {
        val busy = shown(recall).on(Reveal(t0 + 5.seconds)).first.on(Rate(3, t0 + 6.seconds)).first
        for (event in listOf(Rate(4, t0 + 7.seconds), Pick("stdio", t0), Reveal(t0), Type("x"), ShowLesson(lessonX))) {
            assertEquals(busy to emptyList(), busy.on(event), "busy card and $event")
        }

        val graded = shown(choice).on(Pick("stdio", t0 + 4.seconds)).first.on(Recorded(lessonX, t0 + 4.seconds)).first
        assertEquals(CardStep.Graded("stdio", correct = true, detour = null), assertIs<SessionState.Card>(graded).step)
        for (event in listOf(Rate(4, t0), Pick("gRPC", t0), Reveal(t0))) {
            assertEquals(graded to emptyList(), graded.on(event), "graded card and $event")
        }
        // A pick on a recall card, or of an option the card does not have, is ignored.
        assertEquals(emptyList(), shown(recall).on(Pick("stdio", t0)).second)
        assertEquals(emptyList(), shown(choice).on(Pick("websocket", t0)).second)
    }

    @Test
    fun fr18_multipleChoiceIsGraded() {
        val card = shown(choice)

        val (busy, effects) = card.on(Pick("stdio", t0 + 4.seconds))
        assertEquals(listOf(RecordReview("l2", 3, t0 + 4.seconds, 4000, ANSWER_MODE_CHOICE, "stdio")), effects)

        val wrong = card.on(Pick("gRPC", t0 + 4.seconds))
        assertEquals(1, (wrong.second.single() as RecordReview).rating)
        val graded = assertIs<SessionState.Card>(wrong.first.on(Recorded(lessonX, t0 + 4.seconds)).first)
        assertEquals(CardStep.Graded("gRPC", correct = false, detour = lessonX), graded.step)
        assertEquals(false, graded.busy)

        val right = assertIs<SessionState.Card>(busy.on(Recorded(lessonX, t0 + 4.seconds)).first)
        assertEquals(right to listOf(SessionEffect.RequestNext), right.on(Continue(t0 + 6.seconds)))
    }

    @Test
    fun fr18_aWrongAnswerOpensTheLessonBehindIt() {
        val again = shown(recall).on(Reveal(t0 + 5.seconds)).first.on(Rate(1, t0 + 6.seconds)).first

        val detour = again.on(Recorded(lessonX, t0 + 6.seconds)).first
        assertEquals(SessionState.Lesson(lessonX, LessonPurpose.AfterCard("x1")), detour)
        assertEquals(detour to listOf(SessionEffect.RequestNext), detour.on(CloseLesson(t0 + 9.seconds)))

        // Without the lesson in the store the detour is skipped.
        assertEquals(again to listOf(SessionEffect.RequestNext), again.on(Recorded(null, t0 + 6.seconds)))

        val wrong = shown(choice).on(Pick("gRPC", t0)).first.on(Recorded(lessonX, t0)).first
        assertEquals(SessionState.Lesson(lessonX, LessonPurpose.AfterCard("l2")), wrong.on(Continue(t0)).first)
    }

    @Test
    fun fr18_theLessonCanBeOpenedOnlyAfterAnswering() {
        val card = shown(recall)
        assertEquals(card to emptyList(), card.on(ShowLesson(lessonX)))

        val revealed = card.on(Type("retrieval")).first.on(Reveal(t0 + 5.seconds)).first as SessionState.Card
        val lesson = revealed.on(ShowLesson(lessonX)).first
        assertEquals(SessionState.Lesson(lessonX, LessonPurpose.FromCard(revealed)), lesson)
        assertEquals(revealed to emptyList(), lesson.on(CloseLesson(t0 + 30.seconds)))
        assertEquals(revealed to emptyList(), revealed.on(ShowLesson(null)))
    }

    @Test
    fun fr18_theNewLessonIsReadBeforeItsCards() {
        val lesson = SessionState.Lesson(lessonX, LessonPurpose.NewLesson)

        assertEquals(lesson to emptyList(), lesson.on(Rate(3, t0)))
        assertEquals(lesson to emptyList(), lesson.on(Pick("stdio", t0)))
        assertEquals(lesson to emptyList(), lesson.on(CloseLesson(t0)))
        assertEquals(
            lesson to listOf(SessionEffect.MarkLessonRead("X", t0 + 5.seconds), SessionEffect.RequestNext),
            lesson.on(LessonRead(t0 + 5.seconds)),
        )
    }

    @Test
    fun fr18_aFailedWriteKeepsTheCard() {
        val revealed = shown(recall).on(Reveal(t0 + 5.seconds)).first as SessionState.Card
        val busy = revealed.on(Rate(3, t0 + 6.seconds)).first

        val failed = busy.on(SessionEvent.RecordFailed).first

        assertEquals(revealed.copy(error = Strings.sessionSaveFailed), failed)
        // The answer can be given again; the error clears.
        val retried = failed.on(Rate(3, t0 + 8.seconds))
        assertEquals(null, (retried.first as SessionState.Card).error)
        assertEquals(1, retried.second.size)
    }

    private val clip = YouTubeClip("zjkBMFhNj_g", 60, 300)
    private val video = LessonInfo("L", "Lesson L", "youtube", null, "https://youtu.be/zjkBMFhNj_g", LessonMedia.Video(VideoWatch(clip)))

    private fun playing(second: Int) = SessionEvent.VideoSample(PlayerSample(second * 1000L, 600_000, 1, null, null))

    @Test
    fun fr16_videoNewLessonIsReadOnlyWhenWatched() {
        var lesson: SessionState = SessionState.Lesson(video, LessonPurpose.NewLesson)
        assertEquals(lesson to emptyList(), lesson.on(LessonRead(t0)))
        for (s in 60..251) lesson = lesson.on(playing(s)).first
        assertEquals(lesson to emptyList(), lesson.on(LessonRead(t0)))
        val (watched, effects) = lesson.on(playing(252))
        val progress = assertIs<LessonMedia.Video>(assertIs<SessionState.Lesson>(watched).media).watch.progress
        assertEquals(listOf<SessionEffect>(SessionEffect.SaveWatch("L", progress)), effects)
        assertEquals(emptyList<SessionEffect>(), watched.on(playing(253)).second)
        val read = watched.on(LessonRead(t0)).second
        assertEquals(SessionEffect.SaveWatch("L", progress), read.first())
        assertEquals(SessionEffect.MarkLessonRead("L", t0), read[1])
    }

    @Test
    fun fr16_unavailableVideoCanBeSkipped() {
        val lesson = SessionState.Lesson(video, LessonPurpose.NewLesson)
        val failed = assertIs<SessionState.Lesson>(lesson.on(SessionEvent.VideoUnavailable(UnavailableReason.TIMEOUT)).first)
        assertEquals(UnavailableReason.TIMEOUT, assertIs<LessonMedia.Video>(failed.media).watch.unavailable)
        val again = assertIs<SessionState.Lesson>(failed.on(SessionEvent.VideoUnavailable(UnavailableReason.OFFLINE)).first)
        assertEquals(UnavailableReason.TIMEOUT, assertIs<LessonMedia.Video>(again.media).watch.unavailable)
        assertEquals(
            listOf(SessionEffect.SaveWatch("L", WatchProgress()), SessionEffect.MarkLessonRead("L", t0), SessionEffect.RequestNext),
            failed.on(LessonRead(t0)).second,
        )
    }

    @Test
    fun fr16_tooSmallClearsWhenThePlayerFitsAgain() {
        val lesson = SessionState.Lesson(video, LessonPurpose.NewLesson)
        val small = assertIs<SessionState.Lesson>(lesson.on(SessionEvent.VideoUnavailable(UnavailableReason.TOO_SMALL)).first)
        val (fits, effects) = small.on(SessionEvent.VideoFits)
        assertEquals(lesson, fits)
        assertEquals(emptyList(), effects)
        // The player is back, so the lesson needs watching again: no "Continue without watching".
        assertEquals(fits to emptyList(), fits.on(LessonRead(t0)))
        val timeout = assertIs<SessionState.Lesson>(lesson.on(SessionEvent.VideoUnavailable(UnavailableReason.TIMEOUT)).first)
        assertEquals(timeout to emptyList(), timeout.on(SessionEvent.VideoFits))
    }

    @Test
    fun fr16_nextVideoLessonIsAFreshLessonState() {
        val other = LessonInfo(
            "M", "Lesson M", "youtube", null, "https://youtu.be/aaaaaaaaaaa",
            LessonMedia.Video(VideoWatch(YouTubeClip("aaaaaaaaaaa", 0, 120))),
        )
        val afterCard = SessionState.Lesson(video, LessonPurpose.AfterCard("x1")).on(playing(60)).first.on(playing(61)).first
        val (closing, effects) = afterCard.on(CloseLesson(t0))
        assertEquals(SessionEffect.RequestNext, effects.last())
        val next = assertIs<SessionState.Lesson>(closing.on(Next(Resolved.ALesson(other), false, t0)).first)
        assertEquals("M", next.lesson.id)
        assertEquals(LessonPurpose.NewLesson, next.purpose)
        assertEquals(other.media, next.media)
        assertEquals("aaaaaaaaaaa", assertIs<LessonMedia.Video>(next.media).watch.clip?.videoId)
    }

    @Test
    fun fr16_leaveScreenSavesAndOtherStatesIgnoreVideoEvents() {
        val lesson = SessionState.Lesson(video, LessonPurpose.NewLesson).on(playing(60)).first.on(playing(61)).first
        val (left, effects) = lesson.on(SessionEvent.LeaveScreen)
        val leftWatch = assertIs<LessonMedia.Video>(assertIs<SessionState.Lesson>(left).media).watch
        assertNull(leftWatch.progress.lastPlayingMs)
        assertEquals(1_000L, leftWatch.progress.watchedMs())
        assertEquals(listOf<SessionEffect>(SessionEffect.SaveWatch("L", leftWatch.progress)), effects)
        // The first sample after coming back starts a new step instead of counting the gap.
        assertEquals(1_000L, assertIs<LessonMedia.Video>(assertIs<SessionState.Lesson>(left.on(playing(62)).first).media).watch.progress.watchedMs())
        val card = shown(recall)
        assertEquals(card to emptyList(), card.on(playing(5)))
        assertEquals(card to emptyList(), card.on(SessionEvent.LeaveScreen))
        val text = SessionState.Lesson(lessonX, LessonPurpose.NewLesson)
        assertEquals(text to emptyList(), text.on(playing(5)))
        assertEquals(text to emptyList(), text.on(SessionEvent.LeaveScreen))
    }

    @Test
    fun fr16_videoBehindACardClosesAtOnce() {
        val back = shown(recall)
        val opened = SessionState.Lesson(video, LessonPurpose.FromCard(back))
        val (closed, effects) = opened.on(CloseLesson(t0))
        assertEquals(back, closed)
        assertEquals(listOf<SessionEffect>(SessionEffect.SaveWatch("L", WatchProgress())), effects)
        val after = SessionState.Lesson(video, LessonPurpose.AfterCard("x1"))
        assertEquals(
            listOf(SessionEffect.SaveWatch("L", WatchProgress()), SessionEffect.RequestNext),
            after.on(CloseLesson(t0)).second,
        )
    }
}
