package lt.ekdev.learnunlock.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.local.StoredLesson
import lt.ekdev.learnunlock.data.local.randomUuidV4
import lt.ekdev.learnunlock.domain.media.ImagePolicy
import lt.ekdev.learnunlock.domain.media.LessonMedia
import lt.ekdev.learnunlock.domain.media.UnavailableReason
import lt.ekdev.learnunlock.domain.media.VideoWatch
import lt.ekdev.learnunlock.domain.media.WatchProgress
import lt.ekdev.learnunlock.domain.media.YouTubeClip
import lt.ekdev.learnunlock.domain.media.parsePlayerSample
import lt.ekdev.learnunlock.domain.media.youTubePlayerHtml
import lt.ekdev.learnunlock.domain.session.CARD_TYPE_EXPLAIN_BACK
import lt.ekdev.learnunlock.domain.session.CardInfo
import lt.ekdev.learnunlock.domain.session.CardKind
import lt.ekdev.learnunlock.domain.session.CardStep
import lt.ekdev.learnunlock.domain.session.LessonInfo
import lt.ekdev.learnunlock.domain.session.LessonPurpose
import lt.ekdev.learnunlock.domain.session.LessonType
import lt.ekdev.learnunlock.domain.session.NextItem
import lt.ekdev.learnunlock.domain.session.Phase
import lt.ekdev.learnunlock.domain.session.PracticePicker
import lt.ekdev.learnunlock.domain.session.RedoPicker
import lt.ekdev.learnunlock.domain.session.Resolved
import lt.ekdev.learnunlock.domain.session.SessionBuilder
import lt.ekdev.learnunlock.domain.session.SessionEffect
import lt.ekdev.learnunlock.domain.session.SessionEvent
import lt.ekdev.learnunlock.domain.session.SessionMachine
import lt.ekdev.learnunlock.domain.session.SessionPlan
import lt.ekdev.learnunlock.domain.session.SessionProgress
import lt.ekdev.learnunlock.domain.session.SessionSnapshot
import lt.ekdev.learnunlock.domain.session.SessionState
import lt.ekdev.learnunlock.domain.session.SessionSummary
import lt.ekdev.learnunlock.domain.session.choiceOptions
import lt.ekdev.learnunlock.domain.session.optionOrder
import lt.ekdev.learnunlock.grading.ExplainGrader
import lt.ekdev.learnunlock.grading.GradeOutcome
import lt.ekdev.learnunlock.text.Strings

/** What the UI sends; the controller adds the time from its clock. */
sealed interface SessionAction {
    data class Type(val text: String) : SessionAction
    data object Reveal : SessionAction
    data class Rate(val rating: Int) : SessionAction
    data class Pick(val option: String) : SessionAction
    data object Continue : SessionAction
    data object ShowLesson : SessionAction
    data object CloseLesson : SessionAction
    data object LessonRead : SessionAction

    /** A final speech result for the explain card (FR-15). */
    data class Heard(val text: String) : SessionAction

    /** "Check" on an explain card. */
    data object Check : SessionAction

    /** Stop waiting for the explain card's grade. */
    data object RateMyself : SessionAction

    /** The raw `window.luSample()` result of the video lesson on screen (FR-16); parsed here. */
    data class VideoSample(val raw: String?) : SessionAction
    data class VideoUnavailable(val reason: UnavailableReason) : SessionAction

    /** The session screen goes away (Home or the activity stopping). */
    data object LeaveScreen : SessionAction

    /** The player fits the screen again after [UnavailableReason.TOO_SMALL]. */
    data object VideoFits : SessionAction
}

/** The session screen's progress header (design §5). */
data class SessionHeader(
    val settled: Int,
    val total: Int,
    val phase: Phase,
    /** FR-01's `reviewsDoneToday` of a fresh build, as the home sync card counts it. */
    val reviewsDoneToday: Int,
    val maxReviews: Int,
)

/**
 * Runs today's session on the local store (FR-18, `add-session-screen` design §5), or a
 * practice or redo round ([mode], `add-daily-gate-blocker` design §6): keeps the plan in
 * the store's meta table under the mode's key, feeds [SessionMachine] with events
 * stamped by [clock], records answers with [LocalStore.recordReview] and calls
 * [onReviewRecorded] once per recorded review (the app requests a push-only sync).
 * Explain answers are graded by [grader] in [scope] (FR-15); the grade only suggests a
 * rating. Actions run one at a time; [open] and [send] launch in [scope].
 */
class SessionController(
    private val store: LocalStore,
    private val clock: Clock,
    private val zone: TimeZone,
    private val scope: CoroutineScope,
    val mode: SessionMode = SessionMode.Daily,
    private val onReviewRecorded: () -> Unit,
    private val grader: ExplainGrader = ExplainGrader.None,
) {
    private val key = mode.metaKey

    private val mutex = Mutex()

    // The running grade request per review id; only the one the card is waiting for lives (FR-15).
    private val gradeJobs = mutableMapOf<String, Job>()
    private val _state = MutableStateFlow<SessionState>(SessionState.Loading)
    private val _summary = MutableStateFlow<SessionSummary>(SessionSummary.Unknown)
    private val _header = MutableStateFlow<SessionHeader?>(null)

    val state: StateFlow<SessionState> = _state.asStateFlow()
    val summary: StateFlow<SessionSummary> = _summary.asStateFlow()
    val header: StateFlow<SessionHeader?> = _header.asStateFlow()

    /**
     * Creates or extends today's plan (a round: keeps an unfinished one of today, else picks
     * a new one) and shows what comes next (the session screen calls it when shown, and Retry). */
    fun open() {
        scope.launch { mutex.withLock { guarded(showFailure = true) { openLocked() } } }
    }

    /** The UI's only way to answer. */
    fun send(action: SessionAction) {
        scope.launch { mutex.withLock { guarded(showFailure = true) { handleLocked(action) } } }
    }

    /** Re-reads [summary] for the home card (stamping completion like [progressToday]). */
    fun refreshSummary() {
        scope.launch { mutex.withLock { guarded(showFailure = false) { updateSummary(clock.now()) } } }
    }

    /**
     * Today's progress for the daily gate (FR-05); null when no plan exists for today.
     * Reads the plan and its rows in one transaction and, like every progress computation
     * here, stores `completedAtMs` the first time a non-empty plan is complete, so the gate
     * never re-locks after a later rejection (design §3, §5). Always the daily plan, in
     * every mode.
     */
    suspend fun progressToday(): SessionProgress? = mutex.withLock {
        val now = clock.now()
        val (text, snapshot) = store.snapshotWithMeta(SessionPlan.META_KEY)
        val plan = SessionPlan.decode(text)?.takeIf { it.date == dateOf(now) } ?: return@withLock null
        val progress = SessionProgress.of(plan, snapshot)
        stampCompletion(SessionPlan.META_KEY, plan, progress, now)
        progress
    }

    // A store failure never freezes the screen: a spinner or a card waiting for its write
    // becomes Failed (with Retry); other states stay, so the action can be repeated. No
    // exception text is kept or shown.
    private suspend fun guarded(showFailure: Boolean, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val current = _state.value
            if (showFailure && (current is SessionState.Loading || (current is SessionState.Card && current.busy))) {
                _state.value = SessionState.Failed(Strings.sessionLoadFailed)
            }
        }
    }

    private suspend fun openLocked() {
        if (mode != SessionMode.Daily) return openRoundLocked()
        val now = clock.now()
        val snapshot = store.snapshot()
        val build = SessionBuilder.build(snapshot, now, zone, store.sessionMaxReviews())
        val stored = SessionPlan.decode(store.metaValue(SessionPlan.META_KEY))
        val plan = if (stored == null || stored.date != dateOf(now)) SessionPlan.from(build, now) else stored.extendedWith(build)
        if (plan != stored) store.putMeta(SessionPlan.META_KEY, plan.encode())
        showNext(now, keepCurrent = stored?.date == plan.date)
    }

    // Practice and redo: an unfinished round of today is kept; otherwise a new pick replaces
    // it (an empty pick is a complete round with nothing to learn). Never extended.
    private suspend fun openRoundLocked() {
        val now = clock.now()
        val (dailyText, snapshot) = store.snapshotWithMeta(SessionPlan.META_KEY)
        val stored = SessionPlan.decode(store.metaValue(key))
        val keep = stored != null && stored.date == dateOf(now) && !SessionProgress.of(stored, snapshot).isComplete
        if (!keep) {
            val ids = when (mode) {
                is SessionMode.Practice -> PracticePicker.pick(snapshot, now, zone, mode.size)
                SessionMode.Redo -> SessionPlan.decode(dailyText)?.let { RedoPicker.pick(it, snapshot, now, zone) }.orEmpty()
                SessionMode.Daily -> emptyList()
            }
            val round = SessionPlan(
                date = dateOf(now),
                startedAtMs = now.toEpochMilliseconds(),
                reviewCardIds = ids,
                lessonId = null,
                lessonCardIds = emptyList(),
            )
            store.putMeta(key, round.encode())
        }
        showNext(now, keepCurrent = keep)
    }

    private suspend fun handleLocked(action: SessionAction) {
        val now = clock.now()
        val event = when (action) {
            is SessionAction.Type -> SessionEvent.Type(action.text)
            SessionAction.Reveal -> SessionEvent.Reveal(now)
            is SessionAction.Rate -> SessionEvent.Rate(action.rating, now)
            is SessionAction.Pick -> SessionEvent.Pick(action.option, now)
            SessionAction.Continue -> SessionEvent.Continue(now)
            SessionAction.ShowLesson -> {
                val card = _state.value as? SessionState.Card ?: return
                SessionEvent.ShowLesson(lessonInfo(card.card.lessonId))
            }
            SessionAction.CloseLesson -> SessionEvent.CloseLesson(now)
            SessionAction.LessonRead -> SessionEvent.LessonRead(now)
            is SessionAction.Heard -> SessionEvent.Heard(action.text)
            // The answer's review id is drawn here, so the grade and the review share it (FR-15).
            SessionAction.Check -> SessionEvent.Check(now, randomUuidV4())
            SessionAction.RateMyself -> SessionEvent.RateMyself
            // Anything that is not a valid sample is ignored (FR-16).
            is SessionAction.VideoSample -> SessionEvent.VideoSample(parsePlayerSample(action.raw) ?: return)
            is SessionAction.VideoUnavailable -> SessionEvent.VideoUnavailable(action.reason)
            SessionAction.LeaveScreen -> SessionEvent.LeaveScreen
            SessionAction.VideoFits -> SessionEvent.VideoFits
        }
        dispatch(event)
    }

    private suspend fun dispatch(event: SessionEvent) {
        val (next, effects) = SessionMachine.reduce(_state.value, event)
        _state.value = next
        cancelGradesNotAwaited(next)
        for (effect in effects) run(effect)
    }

    private suspend fun run(effect: SessionEffect) {
        when (effect) {
            is SessionEffect.RecordReview -> record(effect)
            is SessionEffect.MarkLessonRead -> {
                val plan = storedPlan()
                if (plan != null && plan.lessonId == effect.lessonId && plan.lessonReadAtMs == null) {
                    store.putMeta(key, plan.copy(lessonReadAtMs = effect.at.toEpochMilliseconds()).encode())
                }
            }
            is SessionEffect.SaveWatch ->
                store.putMeta(WatchProgress.metaKey(effect.lessonId), effect.progress.encode())
            SessionEffect.RequestNext -> showNext(clock.now(), keepCurrent = false)
            is SessionEffect.RequestGrade -> requestGrade(effect)
        }
    }

    // A grade request ends as soon as the card stops waiting for it ("Rate myself", a result,
    // another card): no further polling.
    private fun cancelGradesNotAwaited(state: SessionState) {
        val awaited = ((state as? SessionState.Card)?.step as? CardStep.Grading)?.reviewId
        for (id in gradeJobs.keys.filter { it != awaited }) gradeJobs.remove(id)?.cancel()
    }

    // Graded outside the lock; the result is fed back under it. The machine also ignores it
    // unless that answer is still being graded.
    private fun requestGrade(effect: SessionEffect.RequestGrade) {
        gradeJobs.remove(effect.reviewId)?.cancel()
        gradeJobs[effect.reviewId] = scope.launch {
            val outcome = try {
                grader.grade(effect.reviewId, effect.cardId, effect.text, effect.mode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                GradeOutcome.Unavailable
            }
            mutex.withLock {
                gradeJobs.remove(effect.reviewId)
                guarded(showFailure = false) { dispatch(SessionEvent.GradeArrived(effect.reviewId, outcome)) }
            }
        }
    }

    private suspend fun record(effect: SessionEffect.RecordReview) {
        try {
            store.recordReview(
                cardId = effect.cardId,
                rating = effect.rating,
                reviewedAt = effect.reviewedAt,
                durationMs = effect.durationMs,
                answerMode = effect.answerMode,
                answerText = effect.answerText,
                id = effect.id,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            if (store.card(effect.cardId) == null) {
                // The card was removed by a sync: it counts as settled; move on without an error.
                showNext(clock.now(), keepCurrent = false)
            } else {
                dispatch(SessionEvent.RecordFailed)
            }
            return
        } catch (e: Exception) {
            dispatch(SessionEvent.RecordFailed)
            return
        }
        // From here the answer is stored: any failure below ends in Failed via guarded(), never a busy card.
        onReviewRecorded()
        val card = _state.value as? SessionState.Card
        val detour = card?.let { lessonInfo(it.card.lessonId) }
        val now = clock.now()
        updateProgress(now)
        dispatch(SessionEvent.Recorded(detour, now))
    }

    /** Re-reads progress, stamps completion, and sends Next (or keeps the current item on reopen). */
    private suspend fun showNext(now: Instant, keepCurrent: Boolean) {
        repeat(3) { // a card or lesson may vanish between reads; try again
            val (plan, progress, snapshot) = updateProgress(now) ?: return
            val item = progress.next()
            if (keepCurrent && isStillCurrent(_state.value, item)) return
            val resolved = when (item) {
                null -> null
                is NextItem.Card -> cardInfo(item.cardId, plan, snapshot)?.let { Resolved.ACard(it, item.phase) }
                is NextItem.Lesson -> lessonInfo(item.lessonId)?.let { Resolved.ALesson(it) }
            }
            if (item == null || resolved != null) {
                dispatch(SessionEvent.Next(resolved, plan.isEmpty, now))
                return
            }
        }
    }

    // Progress of the stored plan (whatever its date), read with its rows in one transaction;
    // stamps completion; updates header and summary.
    private suspend fun updateProgress(now: Instant): Triple<SessionPlan, SessionProgress, SessionSnapshot>? {
        val (text, snapshot) = store.snapshotWithMeta(key)
        var plan = SessionPlan.decode(text) ?: return null
        val progress = SessionProgress.of(plan, snapshot)
        plan = stampCompletion(key, plan, progress, now)
        val maxReviews = store.sessionMaxReviews()
        val build = SessionBuilder.build(snapshot, now, zone, maxReviews)
        _header.value = SessionHeader(progress.settledCount, progress.totalCount, progress.phase, build.reviewsDoneToday, maxReviews)
        _summary.value = summaryOf(plan, progress)
        return Triple(plan, progress, snapshot)
    }

    /** Stores `completedAtMs` = [now] under [metaKey] the first time a non-empty [plan] is complete; returns the plan as stored. */
    private suspend fun stampCompletion(metaKey: String, plan: SessionPlan, progress: SessionProgress, now: Instant): SessionPlan {
        if (!progress.isComplete || plan.isEmpty || plan.completedAtMs != null) return plan
        val stamped = plan.copy(completedAtMs = now.toEpochMilliseconds())
        store.putMeta(metaKey, stamped.encode())
        return stamped
    }

    private suspend fun updateSummary(now: Instant) {
        val (text, snapshot) = store.snapshotWithMeta(key)
        val plan = SessionPlan.decode(text)?.takeIf { it.date == dateOf(now) }
        if (plan != null) {
            val progress = SessionProgress.of(plan, snapshot)
            _summary.value = summaryOf(stampCompletion(key, plan, progress, now), progress)
            return
        }
        val build = SessionBuilder.build(snapshot, now, zone, store.sessionMaxReviews())
        val title = build.newLesson?.let { store.lessonTitle(it.lessonId) }
        _summary.value = SessionSummary.NotStarted(build.reviews.size, title)
    }

    private fun summaryOf(plan: SessionPlan, progress: SessionProgress): SessionSummary =
        if (progress.isComplete) {
            SessionSummary.Done(nothingToLearn = plan.isEmpty)
        } else {
            SessionSummary.InProgress(progress.settledCount, progress.totalCount)
        }

    // The plan the screen runs on, whatever its date: a session left open past midnight keeps
    // its plan until the next open() (design §2).
    private suspend fun storedPlan(): SessionPlan? = SessionPlan.decode(store.metaValue(key))

    private fun dateOf(now: Instant): String = now.toLocalDateTime(zone).date.toString()

    private suspend fun cardInfo(id: String, plan: SessionPlan, snapshot: SessionSnapshot): CardInfo? {
        val card = store.card(id) ?: return null
        if (snapshot.cards.none { it.id == id }) return null
        val options = choiceOptions(card.type, card.optionsJson, card.answer)
        return CardInfo(
            id = card.id,
            lessonId = card.lessonId,
            prompt = card.prompt,
            answer = card.answer,
            explanation = card.explanation,
            kind = when {
                card.type == CARD_TYPE_EXPLAIN_BACK -> CardKind.Explain
                options != null -> CardKind.Choice(optionOrder(card.id, options, plan.date))
                else -> CardKind.Recall
            },
        )
    }

    private suspend fun lessonInfo(id: String): LessonInfo? =
        store.lesson(id)?.let { LessonInfo(it.id, it.title, it.type, it.bodyMd, it.mediaUrl, mediaOf(it)) }

    // A youtube lesson starts from its stored watched spans (anything undecodable: nothing
    // watched); an image lesson loads only under ImagePolicy (FR-16, FR-23).
    private suspend fun mediaOf(lesson: StoredLesson): LessonMedia = when (lesson.type) {
        LessonType.YOUTUBE -> {
            val clip = YouTubeClip.from(lesson.mediaUrl, lesson.videoStartS, lesson.videoEndS)
            val progress = WatchProgress.decode(store.metaValue(WatchProgress.metaKey(lesson.id))) ?: WatchProgress()
            val badClip = clip != null && youTubePlayerHtml(clip) == null
            LessonMedia.Video(
                VideoWatch(clip, progress).let { if (badClip) it.copy(unavailable = UnavailableReason.BAD_CLIP) else it },
            )
        }
        LessonType.IMAGE -> LessonMedia.Image(lesson.mediaUrl, ImagePolicy.mayLoad(lesson.type, lesson.status, lesson.mediaUrl))
        else -> LessonMedia.None
    }

    // On reopen: keep what is on screen when it is still the next thing (or an answered card
    // or detour waiting for Edgar's Continue/close). Never a card waiting for its write.
    private fun isStillCurrent(state: SessionState, item: NextItem?): Boolean = when (state) {
        is SessionState.Card -> when {
            state.busy -> false
            state.step is CardStep.Graded -> item != null
            else -> item is NextItem.Card && item.cardId == state.card.id
        }
        is SessionState.Lesson -> when (val purpose = state.purpose) {
            LessonPurpose.NewLesson -> item is NextItem.Lesson && item.lessonId == state.lesson.id
            is LessonPurpose.FromCard -> item is NextItem.Card && item.cardId == purpose.back.card.id
            is LessonPurpose.AfterCard -> item != null
        }
        SessionState.Loading, is SessionState.Complete, is SessionState.Failed -> false
    }
}
