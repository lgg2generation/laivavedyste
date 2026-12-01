package lt.ekdev.learnunlock.speech

import kotlin.test.Test
import kotlin.test.assertEquals
import lt.ekdev.learnunlock.session.SessionAction

/** FR-15: "Check" while listening keeps what was said so far. */
class ExplainSpeechTest {

    @Test
    fun fr15_checkWhileListeningKeepsThePartialText() {
        assertEquals(
            listOf(SessionAction.Heard("then generation"), SessionAction.Check),
            explainCheckActions(listening = true, partial = "then generation"),
        )
        assertEquals(listOf(SessionAction.Check), explainCheckActions(listening = true, partial = "  "))
        assertEquals(listOf(SessionAction.Check), explainCheckActions(listening = false, partial = "stale"))
    }
}
