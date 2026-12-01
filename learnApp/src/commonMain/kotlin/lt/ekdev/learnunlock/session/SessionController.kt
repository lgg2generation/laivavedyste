package lt.ekdev.learnunlock.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
import lt.ekdev.learnunlock.domain.session.CardInfo
import lt.ekdev.learnunlock.domain.session.CardKind
import lt.ekdev.learnunlock.domain.session.LessonInfo
import lt.ekdev.learnunlock.domain.session.LessonPurpose
import lt.ekdev.learnunlock.domain.session.NextItem
import lt.ekdev.learnunlock.domain.session.Phase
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
 * Runs today's session on the local store (FR-18, `add-session-screen` design §5): keeps
 * the day's [SessionPlan] in the store's meta table, feeds [SessionMachine] with events
 * stamped by [clock], records answers with [LocalStore.recordReview] and calls
 * [onReviewRecorded] once per recorded review (the app requests a push-only sync).
 * Actions run one at a time; [open] and [send] launch in [scope].
 */
class SessionController(
    private val store: LocalStore,
    private val clock: Clock,
    private val zone: TimeZone,
    private val scope: CoroutineScope,
    private val onReviewRecorded: () -> Unit,
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow<SessionState>(SessionState.Loading)
    private val _summary = MutableStateFlow<SessionSummary>(SessionSummary.Unknown)
    private val _header = MutableStateFlow<SessionHeader?>(null)

    val state: StateFlow<SessionState> = _state.asStateFlow()
    val summary: StateFlow<SessionSummary> = _summary.asStateFlow()
    val header: StateFlow<SessionHeader?> = _header.asStateFlow()

    /** Creates or extends today's plan and shows what comes next (the session screen calls it when shown). */
    fun open() {
        scope.launch { guarded { mutex.withLock { openLocked() } } }
    }

    /** The UI's only way to answer. */
    fun send(action: SessionAction) {
        scope.launch { guarded { mutex.withLock { handleLocked(action) } } }
    }

    /** Re-reads [summary] for the home card. */
    fun refreshSummary() {
        scope.launch { guarded { mutex.withLock { updateSummary(clock.now()) } } }
    }

    /** Today's progress for the daily gate (FR-05); null when no plan exists for today. */
    suspend fun progressToday(): SessionProgress? {
        val plan = todaysPlan(clock.now()) ?: return null
        return SessionProgress.of(plan, store.snapshot())
    }

    // A failing store leaves the state as it is; no exception text is kept or shown.
    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Unit
        }
    }

    private suspend fun openLocked() {
        val now = clock.now()
        val snapshot = store.snapshot()
        val build = SessionBuilder.build(snapshot, now, zone, store.sessionMaxReviews())
        val stored = SessionPlan.decode(store.metaValue(SessionPlan.META_KEY))
        val plan = if (stored == null || stored.date != dateOf(now)) SessionPlan.from(build, now) else stored.extendedWith(build)
        if (plan != stored) store.putMeta(SessionPlan.META_KEY, plan.encode())
        showNext(now, keepCurrent = stored?.date == plan.date)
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
        }
        dispatch(event)
    }

    private suspend fun dispatch(event: SessionEvent) {
        val (next, effects) = SessionMachine.reduce(_state.value, event)
        _state.value = next
        for (effect in effects) run(effect)
    }

    private suspend fun run(effect: SessionEffect) {
        when (effect) {
            is SessionEffect.RecordReview -> record(effect)
            is SessionEffect.MarkLessonRead -> {
                val plan = storedPlan()
                if (plan != null && plan.lessonId == effect.lessonId && plan.lessonReadAtMs == null) {
                    store.putMeta(SessionPlan.META_KEY, plan.copy(lessonReadAtMs = effect.at.toEpochMilliseconds()).encode())
                }
            }
            SessionEffect.RequestNext -> showNext(clock.now(), keepCurrent = false)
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
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            // The card was removed by a sync: it counts as settled; move on without an error.
            showNext(clock.now(), keepCurrent = false)
            return
        } catch (e: Exception) {
            dispatch(SessionEvent.RecordFailed)
            return
        }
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

    // Progress of the stored plan; stamps `completedAtMs` once for a non-empty plan; updates header and summary.
    private suspend fun updateProgress(now: Instant): Triple<SessionPlan, SessionProgress, SessionSnapshot>? {
        var plan = storedPlan() ?: return null
        val snapshot = store.snapshot()
        val progress = SessionProgress.of(plan, snapshot)
        if (progress.isComplete && !plan.isEmpty && plan.completedAtMs == null) {
            plan = plan.copy(completedAtMs = now.toEpochMilliseconds())
            store.putMeta(SessionPlan.META_KEY, plan.encode())
        }
        val maxReviews = store.sessionMaxReviews()
        val build = SessionBuilder.build(snapshot, now, zone, maxReviews)
        _header.value = SessionHeader(progress.settledCount, progress.totalCount, progress.phase, build.reviewsDoneToday, maxReviews)
        _summary.value = summaryOf(plan, progress)
        return Triple(plan, progress, snapshot)
    }

    private suspend fun updateSummary(now: Instant) {
        val plan = todaysPlan(now)
        if (plan != null) {
            _summary.value = summaryOf(plan, SessionProgress.of(plan, store.snapshot()))
            return
        }
        val build = SessionBuilder.build(store.snapshot(), now, zone, store.sessionMaxReviews())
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
    private suspend fun storedPlan(): SessionPlan? = SessionPlan.decode(store.metaValue(SessionPlan.META_KEY))

    private suspend fun todaysPlan(now: Instant): SessionPlan? = storedPlan()?.takeIf { it.date == dateOf(now) }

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
            kind = if (options != null) CardKind.Choice(optionOrder(card.id, options, plan.date)) else CardKind.Recall,
        )
    }

    private suspend fun lessonInfo(id: String): LessonInfo? =
        store.lesson(id)?.let { LessonInfo(it.id, it.title, it.type, it.bodyMd, it.mediaUrl) }

    private fun isStillCurrent(state: SessionState, item: NextItem?): Boolean = when (state) {
        is SessionState.Card -> item is NextItem.Card && item.cardId == state.card.id
        is SessionState.Lesson -> when (val purpose = state.purpose) {
            LessonPurpose.NewLesson -> item is NextItem.Lesson && item.lessonId == state.lesson.id
            is LessonPurpose.FromCard -> item is NextItem.Card && item.cardId == purpose.back.card.id
            is LessonPurpose.AfterCard -> item != null
        }
        SessionState.Loading, is SessionState.Complete -> false
    }
}
