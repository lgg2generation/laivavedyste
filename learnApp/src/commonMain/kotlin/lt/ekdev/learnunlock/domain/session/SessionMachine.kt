package lt.ekdev.learnunlock.domain.session

import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.domain.media.LessonMedia
import lt.ekdev.learnunlock.domain.media.PlayerSample
import lt.ekdev.learnunlock.domain.media.UnavailableReason
import lt.ekdev.learnunlock.domain.media.WatchProgress
import lt.ekdev.learnunlock.grading.Grade
import lt.ekdev.learnunlock.grading.GradeOutcome
import lt.ekdev.learnunlock.text.Strings

/** How a card is answered. [Choice.options] are in display order ([optionOrder]). */
sealed interface CardKind {
    data object Recall : CardKind
    data class Choice(val options: List<String>) : CardKind

    /** `explain_back`: explained in Edgar's own words, spoken or typed, and graded (FR-15). */
    data object Explain : CardKind
}

/** A card's content as the session shows it; resolved from the store by the controller. */
data class CardInfo(
    val id: String,
    val lessonId: String,
    val prompt: String,
    val answer: String?,
    val explanation: String?,
    val kind: CardKind,
)

/** A lesson as the session shows it; [media] as resolved by the controller (stored watch progress included). */
data class LessonInfo(
    val id: String,
    val title: String,
    val type: String,
    val bodyMd: String?,
    val mediaUrl: String?,
    val media: LessonMedia = LessonMedia.None,
)

sealed interface CardStep {
    /** Recall, before "Show answer". */
    data class Prompt(val typed: String) : CardStep

    /** Recall, answer and rating buttons shown; [answeredAt] ends the timed duration. */
    data class Revealed(val typed: String, val answeredAt: Instant) : CardStep

    /** Multiple choice, options shown. */
    data object Choosing : CardStep

    /** Multiple choice, already recorded; [detour] is the card's lesson, opened by Continue when wrong. */
    data class Graded(val picked: String, val correct: Boolean, val detour: LessonInfo?) : CardStep

    /** Explain, before "Check"; [spoken] once recognized text was appended (FR-15). */
    data class Answering(val text: String, val spoken: Boolean) : CardStep

    /** Explain, checked at [checkedAt] as review [reviewId]; waiting for its grade. */
    data class Grading(val text: String, val spoken: Boolean, val checkedAt: Instant, val reviewId: String) : CardStep

    /**
     * Explain, the answer and ratings shown. [grade] null: none was asked ([asked] false, a
     * blank answer) or none came ([asked] true: unavailable or "Rate myself").
     */
    data class ExplainResult(
        val text: String,
        val spoken: Boolean,
        val checkedAt: Instant,
        val reviewId: String,
        val grade: Grade?,
        val asked: Boolean,
    ) : CardStep
}

sealed interface LessonPurpose {
    /** Today's new lesson, read before its cards. */
    data object NewLesson : LessonPurpose

    /** Opened after a wrong answer to [cardId]; closing it moves on. */
    data class AfterCard(val cardId: String) : LessonPurpose

    /** Opened from an answered card; closing it returns to [back] exactly. */
    data class FromCard(val back: SessionState.Card) : LessonPurpose
}

/** A rating waiting for its store write ([picked] for choice); while set the card is busy and ignores answers. */
data class PendingAnswer(val rating: Int, val picked: String? = null)

sealed interface SessionState {
    data object Loading : SessionState

    /** [media] starts as the lesson's and follows the player (FR-16). */
    data class Lesson(
        val lesson: LessonInfo,
        val purpose: LessonPurpose,
        val media: LessonMedia = lesson.media,
    ) : SessionState

    data class Card(
        val card: CardInfo,
        val phase: Phase,
        val step: CardStep,
        val shownAt: Instant,
        val pending: PendingAnswer? = null,
        val error: String? = null,
    ) : SessionState {
        val busy: Boolean get() = pending != null
    }

    data class Complete(val nothingToLearn: Boolean) : SessionState

    /** The store could not be read or written; the screen offers to try again ([message] is from [Strings]). */
    data class Failed(val message: String) : SessionState
}

/** What the controller resolved for `SessionProgress.next()`. */
sealed interface Resolved {
    data class ACard(val card: CardInfo, val phase: Phase) : Resolved
    data class ALesson(val lesson: LessonInfo) : Resolved
}

/** Inputs of [SessionMachine.reduce]; times are stamped by the controller from its clock. */
sealed interface SessionEvent {
    data class Type(val text: String) : SessionEvent
    data class Reveal(val at: Instant) : SessionEvent
    data class Rate(val rating: Int, val at: Instant) : SessionEvent
    data class Pick(val option: String, val at: Instant) : SessionEvent

    /** A final speech result for the explain card on screen; appended with [appendHeard] (FR-15). */
    data class Heard(val text: String) : SessionEvent

    /** "Check" on an explain card; [reviewId] is the answer's new review id, drawn by the controller. */
    data class Check(val at: Instant, val reviewId: String) : SessionEvent

    /** The grader's answer for [reviewId]; ignored unless that answer is still being graded. */
    data class GradeArrived(val reviewId: String, val outcome: GradeOutcome) : SessionEvent

    /** Stop waiting for the grade and rate without it. */
    data object RateMyself : SessionEvent
    data class Continue(val at: Instant) : SessionEvent

    /** [lesson] is the current card's lesson (null when the store no longer holds it). */
    data class ShowLesson(val lesson: LessonInfo?) : SessionEvent
    data class CloseLesson(val at: Instant) : SessionEvent
    data class LessonRead(val at: Instant) : SessionEvent

    /** A parsed player sample of the video lesson on screen (FR-16). */
    data class VideoSample(val sample: PlayerSample) : SessionEvent

    /** The video lesson on screen cannot play. */
    data class VideoUnavailable(val reason: UnavailableReason) : SessionEvent

    /** The session screen goes away (Home, or the activity stops): watched parts are stored. */
    data object LeaveScreen : SessionEvent

    /** The player fits the screen again: clears only [UnavailableReason.TOO_SMALL]. */
    data object VideoFits : SessionEvent

    /** The pending answer was stored; [detour] is the card's lesson, or null if missing. */
    data class Recorded(val detour: LessonInfo?, val at: Instant) : SessionEvent
    data object RecordFailed : SessionEvent

    /** The next item, or null when complete; [nothingToLearn] for an empty plan. */
    data class Next(val item: Resolved?, val nothingToLearn: Boolean, val at: Instant) : SessionEvent
}

sealed interface SessionEffect {
    data class RecordReview(
        val cardId: String,
        val rating: Int,
        val reviewedAt: Instant,
        val durationMs: Long,
        val answerMode: String,
        val answerText: String?,
        /** The review id drawn at "Check" (explain cards); null draws a new one. */
        val id: String? = null,
    ) : SessionEffect

    /** Ask the grader for a grade of explain answer [reviewId] (FR-15); answered by [SessionEvent.GradeArrived]. */
    data class RequestGrade(val reviewId: String, val cardId: String, val text: String, val mode: String) : SessionEffect

    data class MarkLessonRead(val lessonId: String, val at: Instant) : SessionEffect

    /** Store a video lesson's watched spans under meta `video_watch:<lessonId>` (FR-16). */
    data class SaveWatch(val lessonId: String, val progress: WatchProgress) : SessionEffect

    /** Re-read progress from the store and send [SessionEvent.Next]. */
    data object RequestNext : SessionEffect
}

const val ANSWER_MODE_TYPED = "typed"
const val ANSWER_MODE_CHOICE = "choice"
const val ANSWER_MODE_SPOKEN = "spoken"

/**
 * The session's pure state machine (FR-18, `add-session-screen` design §4): retrieval
 * before re-reading, one record per answer, a wrong answer opens the lesson behind it.
 * Order is never decided here: [SessionEvent.Next] carries what progress says comes next.
 */
object SessionMachine {

    fun reduce(state: SessionState, event: SessionEvent): Pair<SessionState, List<SessionEffect>> {
        if (event is SessionEvent.Next) return next(event) to emptyList()
        return when (state) {
            is SessionState.Card -> onCard(state, event)
            is SessionState.Lesson -> onLesson(state, event)
            SessionState.Loading, is SessionState.Complete, is SessionState.Failed -> state to emptyList()
        }
    }

    private fun next(event: SessionEvent.Next): SessionState = when (val item = event.item) {
        null -> SessionState.Complete(event.nothingToLearn)
        is Resolved.ALesson -> SessionState.Lesson(item.lesson, LessonPurpose.NewLesson)
        is Resolved.ACard -> SessionState.Card(
            card = item.card,
            phase = item.phase,
            step = when (item.card.kind) {
                is CardKind.Choice -> CardStep.Choosing
                CardKind.Explain -> CardStep.Answering("", spoken = false)
                CardKind.Recall -> CardStep.Prompt("")
            },
            shownAt = event.at,
        )
    }

    private fun onCard(state: SessionState.Card, event: SessionEvent): Pair<SessionState, List<SessionEffect>> {
        val unchanged = state to emptyList<SessionEffect>()
        val step = state.step
        return when (event) {
            is SessionEvent.Type -> when {
                state.busy -> unchanged
                step is CardStep.Prompt -> state.copy(step = step.copy(typed = event.text)) to emptyList()
                step is CardStep.Answering -> state.copy(step = step.copy(text = event.text)) to emptyList()
                else -> unchanged
            }

            is SessionEvent.Heard ->
                if (!state.busy && step is CardStep.Answering && event.text.isNotBlank()) {
                    state.copy(step = CardStep.Answering(appendHeard(step.text, event.text), spoken = true)) to emptyList()
                } else {
                    unchanged
                }

            is SessionEvent.Check -> {
                if (state.busy || step !is CardStep.Answering) return unchanged
                val text = sanitizeAnswerText(step.text)
                val mode = if (step.spoken) ANSWER_MODE_SPOKEN else ANSWER_MODE_TYPED
                if (text == null) {
                    // Nothing to grade: straight to the result, no grade asked.
                    state.copy(
                        step = CardStep.ExplainResult(step.text, step.spoken, event.at, event.reviewId, grade = null, asked = false),
                        error = null,
                    ) to emptyList()
                } else {
                    state.copy(step = CardStep.Grading(step.text, step.spoken, event.at, event.reviewId), error = null) to
                        listOf(SessionEffect.RequestGrade(event.reviewId, state.card.id, text, mode))
                }
            }

            is SessionEvent.GradeArrived ->
                if (step is CardStep.Grading && step.reviewId == event.reviewId) {
                    val grade = (event.outcome as? GradeOutcome.Graded)?.grade
                    state.copy(step = step.toResult(grade)) to emptyList()
                } else {
                    unchanged
                }

            SessionEvent.RateMyself ->
                if (step is CardStep.Grading) state.copy(step = step.toResult(null)) to emptyList() else unchanged

            is SessionEvent.Reveal ->
                if (!state.busy && step is CardStep.Prompt) {
                    state.copy(step = CardStep.Revealed(step.typed, event.at), error = null) to emptyList()
                } else {
                    unchanged
                }

            is SessionEvent.Rate ->
                if (!state.busy && step is CardStep.Revealed && event.rating in 1..4) {
                    state.copy(pending = PendingAnswer(event.rating), error = null) to listOf(
                        SessionEffect.RecordReview(
                            cardId = state.card.id,
                            rating = event.rating,
                            reviewedAt = event.at,
                            durationMs = clampDurationMs(step.answeredAt.toEpochMilliseconds() - state.shownAt.toEpochMilliseconds()),
                            answerMode = ANSWER_MODE_TYPED,
                            answerText = sanitizeAnswerText(step.typed),
                        ),
                    )
                } else if (!state.busy && step is CardStep.ExplainResult && event.rating in 1..4) {
                    state.copy(pending = PendingAnswer(event.rating), error = null) to listOf(
                        SessionEffect.RecordReview(
                            cardId = state.card.id,
                            rating = event.rating,
                            reviewedAt = event.at,
                            durationMs = clampDurationMs(step.checkedAt.toEpochMilliseconds() - state.shownAt.toEpochMilliseconds()),
                            answerMode = if (step.spoken) ANSWER_MODE_SPOKEN else ANSWER_MODE_TYPED,
                            answerText = sanitizeAnswerText(step.text),
                            id = step.reviewId,
                        ),
                    )
                } else {
                    unchanged
                }

            is SessionEvent.Pick -> {
                val kind = state.card.kind
                if (!state.busy && step is CardStep.Choosing && kind is CardKind.Choice && event.option in kind.options) {
                    val rating = choiceRating(event.option, state.card.answer)
                    state.copy(pending = PendingAnswer(rating, event.option), error = null) to listOf(
                        SessionEffect.RecordReview(
                            cardId = state.card.id,
                            rating = rating,
                            reviewedAt = event.at,
                            durationMs = clampDurationMs(event.at.toEpochMilliseconds() - state.shownAt.toEpochMilliseconds()),
                            answerMode = ANSWER_MODE_CHOICE,
                            answerText = sanitizeAnswerText(event.option),
                        ),
                    )
                } else {
                    unchanged
                }
            }

            is SessionEvent.Recorded -> {
                val pending = state.pending ?: return unchanged
                when (step) {
                    is CardStep.Choosing -> {
                        val correct = pending.rating >= 2
                        state.copy(
                            step = CardStep.Graded(pending.picked ?: "", correct, if (correct) null else event.detour),
                            pending = null,
                        ) to emptyList()
                    }
                    else ->
                        if (pending.rating == 1 && event.detour != null) {
                            SessionState.Lesson(event.detour, LessonPurpose.AfterCard(state.card.id)) to emptyList()
                        } else {
                            state to listOf(SessionEffect.RequestNext)
                        }
                }
            }

            SessionEvent.RecordFailed ->
                if (state.busy) state.copy(pending = null, error = Strings.sessionSaveFailed) to emptyList() else unchanged

            is SessionEvent.Continue ->
                if (!state.busy && step is CardStep.Graded) {
                    val detour = step.detour
                    if (!step.correct && detour != null) {
                        SessionState.Lesson(detour, LessonPurpose.AfterCard(state.card.id)) to emptyList()
                    } else {
                        state to listOf(SessionEffect.RequestNext)
                    }
                } else {
                    unchanged
                }

            is SessionEvent.ShowLesson -> {
                val lesson = event.lesson
                val answered = step is CardStep.Revealed || step is CardStep.Graded || step is CardStep.ExplainResult
                if (!state.busy && answered && lesson != null) {
                    SessionState.Lesson(lesson, LessonPurpose.FromCard(state)) to emptyList()
                } else {
                    unchanged
                }
            }

            is SessionEvent.CloseLesson, is SessionEvent.LessonRead, is SessionEvent.Next,
            is SessionEvent.VideoSample, is SessionEvent.VideoUnavailable, SessionEvent.LeaveScreen, SessionEvent.VideoFits,
            -> unchanged
        }
    }

    private fun CardStep.Grading.toResult(grade: Grade?) =
        CardStep.ExplainResult(text, spoken, checkedAt, reviewId, grade, asked = true)

    private fun onLesson(state: SessionState.Lesson, event: SessionEvent): Pair<SessionState, List<SessionEffect>> {
        val video = state.media as? LessonMedia.Video
        // Watched spans are stored whenever the lesson is left or marked read (FR-16).
        val save: List<SessionEffect> = video?.let { listOf(SessionEffect.SaveWatch(state.lesson.id, it.watch.progress)) }.orEmpty()
        when (event) {
            is SessionEvent.VideoSample -> {
                video ?: return state to emptyList()
                val watch = video.watch.onSample(event.sample)
                val next = state.copy(media = LessonMedia.Video(watch))
                val flipped = watch.isDone && !video.watch.isDone
                return next to if (flipped) listOf(SessionEffect.SaveWatch(state.lesson.id, watch.progress)) else emptyList()
            }
            is SessionEvent.VideoUnavailable -> {
                if (video == null || video.watch.unavailable != null) return state to emptyList()
                return state.copy(media = LessonMedia.Video(video.watch.copy(unavailable = event.reason))) to emptyList()
            }
            SessionEvent.VideoFits -> {
                if (video == null || video.watch.unavailable != UnavailableReason.TOO_SMALL) return state to emptyList()
                return state.copy(media = LessonMedia.Video(video.watch.copy(unavailable = null))) to emptyList()
            }
            // Playback stops with the screen: the next sample starts a new step (FR-16).
            SessionEvent.LeaveScreen -> {
                video ?: return state to emptyList()
                val watch = video.watch.copy(progress = video.watch.progress.copy(lastPlayingMs = null))
                return state.copy(media = LessonMedia.Video(watch)) to listOf(SessionEffect.SaveWatch(state.lesson.id, watch.progress))
            }
            else -> Unit
        }
        return when (val purpose = state.purpose) {
            LessonPurpose.NewLesson ->
                // A youtube new lesson is read only once watched or when it cannot play (FR-16).
                if (event is SessionEvent.LessonRead && (video == null || video.mayMarkRead)) {
                    state to save + listOf(SessionEffect.MarkLessonRead(state.lesson.id, event.at), SessionEffect.RequestNext)
                } else {
                    state to emptyList()
                }
            is LessonPurpose.AfterCard ->
                if (event is SessionEvent.CloseLesson) state to save + SessionEffect.RequestNext else state to emptyList()
            is LessonPurpose.FromCard ->
                if (event is SessionEvent.CloseLesson) purpose.back to save else state to emptyList()
        }
    }
}
