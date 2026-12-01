package lt.ekdev.learnunlock.domain.blocker

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.text.Strings

/** Where the block screen and the home card send Edgar for the gate's state. */
enum class GateAction { SESSION, REDO, PRACTICE }

/** The button for [status]: today's session, a redo round or a practice round; null when none helps. */
fun gateAction(status: GateStatus): GateAction? = when (status.state) {
    GateState.LOCKED_SESSION -> GateAction.SESSION
    GateState.LOCKED_REDO -> GateAction.REDO
    GateState.OPEN, GateState.OUT_OF_TIME -> GateAction.PRACTICE
    GateState.LOCKED_NO_CONTENT, GateState.EMERGENCY -> null
}

/** "Answer 4 cards properly". */
fun redoButtonLabel(count: Int): String = Strings.gateRedoPrefix + " " + count + " " + Strings.gateRedoSuffix

/** The label of the button for [action] with [status]. */
fun gateActionLabel(action: GateAction, status: GateStatus): String = when (action) {
    GateAction.SESSION -> Strings.gateOpenSession
    GateAction.REDO -> redoButtonLabel(status.redoCount)
    GateAction.PRACTICE -> Strings.gateEarnMoreTime
}

/** "3.5" for 7 half cards. */
fun halvesText(halves: Int): String = (halves / 2).toString() + if (halves % 2 == 1) ".5" else ""

/** "2026-12-07 08:00" in [zone]. */
fun formatLocalDateTime(instant: Instant, zone: TimeZone): String {
    val t = instant.toLocalDateTime(zone)
    return t.date.toString() + " " + t.hour.toString().padStart(2, '0') + ":" + t.minute.toString().padStart(2, '0')
}

/** The gate's state in lines for the home card and the block screen (design §10). */
fun gateStatusLines(status: GateStatus, now: Instant, zone: TimeZone): List<String> {
    val lines = mutableListOf<String>()
    val towardNext = Strings.gateTowardNext + " " + halvesText(status.halvesTowardNext) + " / " + TOP_UP_CARDS
    when (status.state) {
        GateState.EMERGENCY -> {
            val left = status.emergencyUntil?.let { (it - now).inWholeMilliseconds } ?: 0L
            lines += Strings.gateEmergency + " " + formatMinutes(left)
        }
        GateState.LOCKED_SESSION -> lines += Strings.gateLockedSession + " " + status.settled + " / " + status.total
        GateState.LOCKED_REDO -> lines += Strings.gateLockedRedo + " " + status.redoCount
        GateState.LOCKED_NO_CONTENT -> lines += Strings.gateNoContent
        GateState.OPEN -> {
            lines += Strings.gateOpen + " " + formatMinutes(status.remainingMs)
            lines += towardNext
        }
        GateState.OUT_OF_TIME -> {
            lines += Strings.gateOutOfTime
            lines += towardNext
        }
    }
    lines += Strings.gateEmergenciesLeft + " " + status.emergenciesLeft
    status.nextEmergencyAt?.let { lines += Strings.gateNextEmergency + " " + formatLocalDateTime(it, zone) }
    return lines
}
