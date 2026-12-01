package lt.ekdev.learnunlock.domain.blocker

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import lt.ekdev.learnunlock.domain.session.ANSWER_MODE_CHOICE
import lt.ekdev.learnunlock.domain.session.SnapshotReview
import lt.ekdev.learnunlock.domain.session.SyncState

/** Minutes unlocked by passing the daily gate (FR-05). */
const val DAILY_GATE_MINUTES = 20

/** Whole cards of counted weight per top-up, and the minutes a top-up adds (FR-06). */
const val TOP_UP_CARDS = 5
const val TOP_UP_MINUTES = 20

/** Cards in a practice round (FR-06). */
const val PRACTICE_ROUND_SIZE = 5

/** Wall-clock length of an emergency unlock, and how many may start in 7 days (FR-08). */
const val EMERGENCY_MINUTES = 5
const val EMERGENCY_PER_WEEK = 3
val EMERGENCY_DURATION: Duration = EMERGENCY_MINUTES.minutes
val EMERGENCY_WINDOW: Duration = 7.days

/** One foreground-use report is clamped to 0..this (FR-06). */
const val MAX_USAGE_REPORT_MS = 60_000L

private const val MINUTE_MS = 60_000L
private const val HALVES_PER_TOP_UP = TOP_UP_CARDS * 2

/**
 * What the gate needs of today's session (from `SessionController.progressToday()` and the
 * stored plan). [cardIds] are the plan's review card ids, then its lesson card ids.
 */
data class TodaySession(
    val date: LocalDate,
    val startedAt: Instant,
    val completedAt: Instant?,
    val complete: Boolean,
    val empty: Boolean,
    val settled: Int,
    val total: Int,
    val cardIds: List<String>,
)

/** Every input of [GateRules.evaluate], read from the store by `GateController.refresh()`. */
data class GateInput(
    /** Null when no plan is stored. */
    val session: TodaySession?,
    /** Ids of the cards the store holds. */
    val heldCardIds: Set<String>,
    /** At least one lesson with status active is in the store. */
    val hasActiveContent: Boolean,
    /** All review rows; the rules filter them. */
    val answers: List<SnapshotReview>,
    /** Meta `gate_usage`. */
    val usage: DailyUsage?,
    val emergencies: List<EmergencyUnlock>,
)

enum class GateState { EMERGENCY, LOCKED_SESSION, LOCKED_REDO, LOCKED_NO_CONTENT, OPEN, OUT_OF_TIME }

data class GateStatus(
    val state: GateState,
    /** Today's plan's settled and total cards (0 and 0 without a plan for today). */
    val settled: Int,
    val total: Int,
    /** Plan cards that still need a real answer today (`LOCKED_REDO`). */
    val redoCount: Int,
    val unlockedMs: Long,
    val usedMs: Long,
    val remainingMs: Long,
    /** Half cards toward the next top-up, 0..9 (7 is "3.5 of 5 cards"). */
    val halvesTowardNext: Int,
    /** End of the running emergency unlock, or null. */
    val emergencyUntil: Instant?,
    val emergenciesLeft: Int,
    /** When none is left: when the next one becomes available. */
    val nextEmergencyAt: Instant?,
) {
    /** Only `OPEN` and `EMERGENCY` let a blocked app or site stay in front (FR-05). */
    val allowsBlocked: Boolean get() = state == GateState.OPEN || state == GateState.EMERGENCY

    companion object {
        /** Before the first refresh: locked, nothing known. */
        val Initial = GateStatus(
            state = GateState.LOCKED_SESSION, settled = 0, total = 0, redoCount = 0,
            unlockedMs = 0, usedMs = 0, remainingMs = 0, halvesTowardNext = 0,
            emergencyUntil = null, emergenciesLeft = EMERGENCY_PER_WEEK, nextEmergencyAt = null,
        )
    }
}

/**
 * Foreground use of blocked apps on one local [date] (FR-06), stored as JSON in the meta
 * table under `gate_usage`.
 */
data class DailyUsage(val date: LocalDate, val usedMs: Long) {

    fun encode(): String = buildJsonObject {
        put("date", date.toString())
        put("usedMs", usedMs)
    }.toString()

    companion object {
        const val META_KEY = "gate_usage"

        /** [usage] plus [ms] (clamped to 0..60 000) on [now]'s local date; a new date starts at 0. */
        fun add(usage: DailyUsage?, ms: Long, now: Instant, zone: TimeZone): DailyUsage {
            val today = now.toLocalDateTime(zone).date
            val base = if (usage != null && usage.date == today) usage.usedMs else 0L
            return DailyUsage(today, base + ms.coerceIn(0L, MAX_USAGE_REPORT_MS))
        }

        /** The stored usage, or null when [text] is missing or not valid. */
        fun decode(text: String?): DailyUsage? {
            if (text == null) return null
            return try {
                val obj = Json.parseToJsonElement(text) as? JsonObject ?: return null
                val date = (obj["date"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
                val used = (obj["usedMs"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: return null
                if (used < 0) null else DailyUsage(LocalDate.parse(date), used)
            } catch (e: SerializationException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }
}

/** The daily gate, top-ups, anti-gaming and emergency unlocks as one pure decision (FR-05 to FR-08). */
object GateRules {

    /**
     * FR-07: not too fast, and either multiple choice or a non-blank typed or spoken text.
     * One rule for the gate and for top-ups.
     */
    fun isRealAnswer(r: SnapshotReview): Boolean =
        !r.tooFast && (r.answerMode == ANSWER_MODE_CHOICE || r.hasAnswerText)

    /** Toward top-ups, in half cards: 0 when not real, 1 for multiple choice, 2 otherwise. */
    fun answerWeightHalves(r: SnapshotReview): Int = when {
        !isRealAnswer(r) -> 0
        r.answerMode == ANSWER_MODE_CHOICE -> 1
        else -> 2
    }

    /** Whether `startEmergency` may log a new unlock now (FR-08). */
    fun canStartEmergency(status: GateStatus): Boolean = !status.allowsBlocked && status.emergenciesLeft > 0

    fun evaluate(input: GateInput, now: Instant, zone: TimeZone): GateStatus {
        val today = now.toLocalDateTime(zone).date
        val running = input.emergencies.firstOrNull { it.startedAt <= now && now < it.endsAt }
        val window = input.emergencies.filter { it.startedAt > now - EMERGENCY_WINDOW }.map { it.startedAt }.sorted()
        val left = (EMERGENCY_PER_WEEK - window.size).coerceAtLeast(0)
        // The day the count drops below the limit: the start that leaves the window then.
        val nextAt = if (left == 0) window[window.size - EMERGENCY_PER_WEEK] + EMERGENCY_WINDOW else null
        val usedMs = input.usage?.takeIf { it.date == today }?.usedMs ?: 0L

        val base = GateStatus(
            state = GateState.LOCKED_SESSION, settled = 0, total = 0, redoCount = 0,
            unlockedMs = 0, usedMs = usedMs, remainingMs = 0, halvesTowardNext = 0,
            emergencyUntil = running?.endsAt, emergenciesLeft = left, nextEmergencyAt = nextAt,
        )
        val gate = gateStatus(base, input, today, zone)
        return if (running != null) gate.copy(state = GateState.EMERGENCY) else gate
    }

    private fun gateStatus(base: GateStatus, input: GateInput, today: LocalDate, zone: TimeZone): GateStatus {
        val session = input.session?.takeIf { it.date == today } ?: return base
        if (!session.complete) return base.copy(settled = session.settled, total = session.total)
        val counted = base.copy(settled = session.settled, total = session.total)
        val redo = cardsNeedingRealAnswer(session.cardIds, session.startedAt, input.heldCardIds, input.answers, today, zone)
        if (redo.isNotEmpty()) return counted.copy(state = GateState.LOCKED_REDO, redoCount = redo.size)
        if (session.empty && !input.hasActiveContent) return counted.copy(state = GateState.LOCKED_NO_CONTENT)

        val opened = gateOpenedAt(session, input.heldCardIds, input.answers, today, zone)
        val halves = topUpHalves(input.answers, session.cardIds.toSet(), opened, inclusive = session.empty, today, zone)
        val unlocked = (DAILY_GATE_MINUTES + TOP_UP_MINUTES * (halves / HALVES_PER_TOP_UP)) * MINUTE_MS
        val remaining = (unlocked - counted.usedMs).coerceAtLeast(0L)
        return counted.copy(
            state = if (remaining > 0) GateState.OPEN else GateState.OUT_OF_TIME,
            unlockedMs = unlocked,
            remainingMs = remaining,
            halvesTowardNext = halves % HALVES_PER_TOP_UP,
        )
    }

    /** Counted rows (queued or synced) on [today]'s local date. */
    fun countedToday(answers: List<SnapshotReview>, today: LocalDate, zone: TimeZone): List<SnapshotReview> =
        answers.filter { it.syncState != SyncState.REJECTED && it.reviewedAt.toLocalDateTime(zone).date == today }

    /** Each held plan card's earliest real answer today at or after the plan's [startedAt]. */
    private fun firstRealAnswers(
        cardIds: List<String>,
        startedAt: Instant,
        held: Set<String>,
        answers: List<SnapshotReview>,
        today: LocalDate,
        zone: TimeZone,
    ): Map<String, Instant> {
        val plan = cardIds.toSet()
        return countedToday(answers, today, zone)
            .filter { it.cardId in plan && it.cardId in held && it.reviewedAt >= startedAt && isRealAnswer(it) }
            .groupBy { it.cardId }
            .mapValues { (_, rows) -> rows.minOf { it.reviewedAt } }
    }

    /**
     * The plan's [cardIds] the store still holds ([held]) that have no real answer today at
     * or after the plan's [startedAt], in plan order (FR-05).
     */
    fun cardsNeedingRealAnswer(
        cardIds: List<String>,
        startedAt: Instant,
        held: Set<String>,
        answers: List<SnapshotReview>,
        today: LocalDate,
        zone: TimeZone,
    ): List<String> {
        val real = firstRealAnswers(cardIds, startedAt, held, answers, today, zone)
        return cardIds.distinct().filter { it in held && it !in real }
    }

    /**
     * When the gate was passed: the later of the plan's completion and each held plan card's
     * first real answer today; for an empty plan, its start.
     */
    fun gateOpenedAt(
        session: TodaySession,
        held: Set<String>,
        answers: List<SnapshotReview>,
        today: LocalDate,
        zone: TimeZone,
    ): Instant {
        if (session.empty) return session.startedAt
        val completed = session.completedAt ?: session.startedAt
        val latestFirst = firstRealAnswers(session.cardIds, session.startedAt, held, answers, today, zone).values.maxOrNull()
        return if (latestFirst != null && latestFirst > completed) latestFirst else completed
    }

    /**
     * Half cards toward top-ups (FR-06): counted rows on [today] after [opened] (at or after
     * it when [inclusive]) on cards outside today's plan ([planCardIds]: they earned the gate
     * and are never practice cards); each card once, with its highest weight.
     */
    fun topUpHalves(
        answers: List<SnapshotReview>,
        planCardIds: Set<String>,
        opened: Instant,
        inclusive: Boolean,
        today: LocalDate,
        zone: TimeZone,
    ): Int = countedToday(answers, today, zone)
        .filter { it.cardId !in planCardIds }
        .filter { if (inclusive) it.reviewedAt >= opened else it.reviewedAt > opened }
        .groupBy { it.cardId }
        .values
        .sumOf { rows -> rows.maxOf { answerWeightHalves(it) } }
}

/** "4:05" for 245 000 ms (copied from Laivavedys's `FocusGate.kt`). */
fun formatMinutes(millis: Long): String {
    val totalSeconds = (millis.coerceAtLeast(0) + 999) / 1000
    val s = totalSeconds % 60
    return "${totalSeconds / 60}:${if (s < 10) "0" else ""}$s"
}
