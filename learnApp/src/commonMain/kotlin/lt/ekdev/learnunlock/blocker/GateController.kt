package lt.ekdev.learnunlock.blocker

import kotlin.time.TimeMark
import kotlin.time.TimeSource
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
import lt.ekdev.learnunlock.domain.blocker.BlockList
import lt.ekdev.learnunlock.domain.blocker.DailyUsage
import lt.ekdev.learnunlock.domain.blocker.EMERGENCY_DURATION
import lt.ekdev.learnunlock.domain.blocker.GateInput
import lt.ekdev.learnunlock.domain.blocker.GateRules
import lt.ekdev.learnunlock.domain.blocker.GateState
import lt.ekdev.learnunlock.domain.blocker.GateStatus
import lt.ekdev.learnunlock.domain.blocker.TodaySession
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.domain.session.SessionPlan
import lt.ekdev.learnunlock.domain.session.SessionProgress
import lt.ekdev.learnunlock.session.SessionController

/**
 * The daily gate on the local store (FR-05 to FR-08, design §8). [refresh] reads the
 * inputs (the daily [session]'s plan and progress, the snapshot, usage, the emergency log)
 * and caches them; [statusAt] re-evaluates the cached input with no SQL, so the Android
 * service may call it on every window event and tick. Store writes run one at a time.
 *
 * **Threading:** call every function from one thread, the main thread on Android, and give
 * it a [scope] that runs there (the app's `Dispatchers.Main` scope): the cached input, the
 * in-memory usage and the emergency deadline are plain fields, not synchronised. The store
 * itself switches to its own dispatcher for SQL.
 *
 * A running emergency unlock also gets a deadline on [timeSource] (monotonic, immune to
 * clock changes): it ends when either the wall clock or that deadline passes its end.
 */
class GateController(
    private val store: LocalStore,
    private val session: SessionController,
    private val clock: Clock,
    private val zoneOf: () -> TimeZone,
    private val scope: CoroutineScope,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val mutex = Mutex()
    private val _status = MutableStateFlow(GateStatus.Initial)

    /** The latest evaluation, by [refresh], [statusAt] or a usage report. */
    val status: StateFlow<GateStatus> = _status.asStateFlow()

    private var input: GateInput? = null

    // In memory; read from the store once, on the first refresh (design §4).
    private var usage: DailyUsage? = null

    private var usageLoaded = false

    // Use reported since the last write of `gate_usage`.
    private var unsavedMs = 0L

    // The emergency unlock started by this process and its monotonic end.
    private var emergencyId: String? = null
    private var emergencyDeadline: TimeMark? = null

    /** Re-reads the gate's inputs from the store and evaluates them at the clock's time. */
    suspend fun refresh() {
        mutex.withLock { refreshLocked() }
    }

    /** Re-evaluates the cached input at [now] (midnight, the end of an emergency, time left); no store read. */
    fun statusAt(now: Instant): GateStatus {
        val cached = input ?: return _status.value
        var status = GateRules.evaluate(cached.copy(usage = usage), now, zoneOf())
        val deadline = emergencyDeadline
        if (status.state == GateState.EMERGENCY && deadline != null && deadline.hasPassedNow()) {
            // The wall clock was moved back during the unlock: end it by the monotonic clock.
            val ended = cached.emergencies.map { if (it.id == emergencyId && it.endsAt > now) it.copy(endsAt = now) else it }
            status = GateRules.evaluate(cached.copy(usage = usage, emergencies = ended), now, zoneOf())
        }
        _status.value = status
        return status
    }

    /**
     * The Android service measured [ms] of a blocked app or site in front with the screen
     * on (FR-06). Charged only while the gate is `OPEN`; clamped to 0..60 000; written to
     * the store when 15 s have accumulated (and on [flush]).
     */
    fun reportForegroundUse(ms: Long) {
        val now = clock.now()
        if (statusAt(now).state != GateState.OPEN) return
        val before = usage
        val after = DailyUsage.add(before, ms, now, zoneOf())
        val added = after.usedMs - (if (before != null && before.date == after.date) before.usedMs else 0L)
        usage = after
        unsavedMs += added
        statusAt(now)
        if (unsavedMs >= PERSIST_AFTER_MS) {
            unsavedMs = 0
            scope.launch { mutex.withLock { writeUsage() } }
        }
    }

    /** Writes the in-memory usage now (the service calls it when it leaves, unbinds or stops). */
    suspend fun flush() {
        mutex.withLock {
            unsavedMs = 0
            writeUsage()
        }
    }

    /**
     * Starts a 5-minute emergency unlock from [label] (a [BlockList] label; anything else is
     * logged as [UNKNOWN_LABEL], so no URL or screen text can reach the log). Returns false
     * and logs nothing while the gate allows blocked apps, during another emergency, or with
     * none left in the rolling 7 days (FR-08).
     */
    suspend fun startEmergency(label: String): Boolean = mutex.withLock {
        refreshLocked()
        val now = clock.now()
        val current = statusAt(now)
        if (!GateRules.canStartEmergency(current)) return@withLock false
        val safeLabel = if (label in KNOWN_LABELS) label else UNKNOWN_LABEL
        emergencyId = store.recordEmergencyUnlock(now, now + EMERGENCY_DURATION, safeLabel)
        emergencyDeadline = timeSource.markNow() + EMERGENCY_DURATION
        refreshLocked()
        true
    }

    private suspend fun writeUsage() {
        usage?.let { store.putMeta(DailyUsage.META_KEY, it.encode()) }
    }

    private suspend fun refreshLocked() {
        session.progressToday() // stamps completedAtMs the first time today's plan is complete (FR-18)
        val now = clock.now()
        val zone = zoneOf()
        val today = now.toLocalDateTime(zone).date
        val (planText, snapshot) = store.snapshotWithMeta(SessionPlan.META_KEY)
        val plan = SessionPlan.decode(planText)?.takeIf { it.date == today.toString() }
        val todaySession = plan?.let {
            val progress = SessionProgress.of(it, snapshot)
            TodaySession(
                date = today,
                startedAt = Instant.fromEpochMilliseconds(it.startedAtMs),
                completedAt = it.completedAtMs?.let { ms -> Instant.fromEpochMilliseconds(ms) },
                complete = progress.isComplete,
                empty = it.isEmpty,
                settled = progress.settledCount,
                total = progress.totalCount,
                cardIds = it.cardIds,
            )
        }
        if (!usageLoaded) {
            usage = DailyUsage.decode(store.metaValue(DailyUsage.META_KEY))
            usageLoaded = true
        }
        input = GateInput(
            session = todaySession,
            heldCardIds = snapshot.cards.mapTo(HashSet()) { it.id },
            hasActiveContent = snapshot.lessons.any { it.status == LessonStatus.ACTIVE },
            answers = snapshot.reviews,
            usage = usage,
            emergencies = store.emergencyUnlocks(),
        )
        statusAt(now)
    }

    companion object {
        /** Reported use is written to the store once this much has accumulated. */
        const val PERSIST_AFTER_MS = 15_000L

        const val UNKNOWN_LABEL = "Blocked app"

        private val KNOWN_LABELS: Set<String> = BlockList.BLOCKED_APPS.values.toSet() + BlockList.BLOCKED_SITES.values
    }
}
