package lt.ekdev.learnunlock.domain.session

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.domain.blocker.GateRules
import lt.ekdev.learnunlock.domain.blocker.TodaySession

/** The cards of a redo round: today's plan cards that still lack a real answer (FR-05, FR-07). */
object RedoPicker {

    /**
     * The held cards of [plan] (review ids, then lesson card ids) without a real answer on
     * [now]'s local date at or after the plan's start; empty when [plan] is not today's.
     */
    fun pick(plan: SessionPlan, snapshot: SessionSnapshot, now: Instant, zone: TimeZone): List<String> {
        val today = now.toLocalDateTime(zone).date
        if (plan.date != today.toString()) return emptyList()
        val session = TodaySession(
            date = today,
            startedAt = Instant.fromEpochMilliseconds(plan.startedAtMs),
            completedAt = plan.completedAtMs?.let { Instant.fromEpochMilliseconds(it) },
            complete = plan.completedAtMs != null,
            empty = plan.isEmpty,
            settled = 0,
            total = 0,
            cardIds = planCardIds(plan),
        )
        val held = snapshot.cards.mapTo(HashSet()) { it.id }
        return GateRules.cardsNeedingRealAnswer(session, held, snapshot.reviews, today, zone)
    }

    /** The plan's review card ids, then its lesson card ids, each once. */
    fun planCardIds(plan: SessionPlan): List<String> = (plan.reviewCardIds + plan.lessonCardIds).distinct()
}
