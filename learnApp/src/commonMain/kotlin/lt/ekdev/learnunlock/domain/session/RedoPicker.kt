package lt.ekdev.learnunlock.domain.session

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.domain.blocker.GateRules

/** The cards of a redo round: today's plan cards that still lack a real answer (FR-05, FR-07). */
object RedoPicker {

    /**
     * The held cards of [plan] (review ids, then lesson card ids) without a real answer on
     * [now]'s local date at or after the plan's start; empty when [plan] is not today's.
     */
    fun pick(plan: SessionPlan, snapshot: SessionSnapshot, now: Instant, zone: TimeZone): List<String> {
        val today = now.toLocalDateTime(zone).date
        if (plan.date != today.toString()) return emptyList()
        val held = snapshot.cards.mapTo(HashSet()) { it.id }
        val start = Instant.fromEpochMilliseconds(plan.startedAtMs)
        return GateRules.cardsNeedingRealAnswer(plan.cardIds, start, held, snapshot.reviews, today, zone)
    }
}
