package lt.ekdev.learnunlock.domain.blocker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone

/** FR-05, FR-06, FR-08: what the home card and the block screen say. */
class GateTextTest {

    private val zone = TimeZone.of("Europe/Vilnius")
    private val now = Instant.parse("2026-12-01T06:00:00Z")

    @Test
    fun fr06_outOfTimeShowsHalfCardsTowardTheNextTopUp() {
        val status = GateStatus.Initial.copy(state = GateState.OUT_OF_TIME, halvesTowardNext = 7, emergenciesLeft = 2)
        assertEquals(
            listOf("Out of time.", "Cards toward the next +20 min: 3.5 / 5", "Emergency unlocks left this week: 2"),
            gateStatusLines(status, now, zone),
        )
        assertEquals(GateAction.PRACTICE, gateAction(status))
        assertEquals("Earn more time", gateActionLabel(GateAction.PRACTICE, status))
    }

    @Test
    fun fr05_lockedStatesNameWhatIsMissing() {
        val session = GateStatus.Initial.copy(settled = 3, total = 5)
        assertEquals("Locked until today's session is done. Cards done: 3 / 5", gateStatusLines(session, now, zone).first())
        assertEquals(GateAction.SESSION, gateAction(session))
        val redo = GateStatus.Initial.copy(state = GateState.LOCKED_REDO, redoCount = 4)
        assertEquals("Answer 4 cards properly", gateActionLabel(GateAction.REDO, redo))
        assertEquals(null, gateAction(GateStatus.Initial.copy(state = GateState.LOCKED_NO_CONTENT)))
    }

    @Test
    fun fr08_noUnlockLeftShowsWhenTheNextOneComes() {
        val status = GateStatus.Initial.copy(
            state = GateState.EMERGENCY,
            emergencyUntil = Instant.parse("2026-12-01T06:04:10Z"),
            emergenciesLeft = 0,
            nextEmergencyAt = Instant.parse("2026-12-07T06:00:00Z"),
        )
        assertEquals(
            listOf(
                "Emergency unlock. Time left: 4:10",
                "Emergency unlocks left this week: 0",
                "Next emergency unlock: 2026-12-07 08:00",
            ),
            gateStatusLines(status, now, zone),
        )
    }
}
