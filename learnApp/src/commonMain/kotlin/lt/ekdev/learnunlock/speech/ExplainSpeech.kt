package lt.ekdev.learnunlock.speech

import lt.ekdev.learnunlock.session.SessionAction

/**
 * What "Check" sends on an explain card (FR-15): while listening, the partial result on
 * screen is kept as heard text first (the recognizer is cancelled, so its final result
 * never arrives), then [SessionAction.Check].
 */
fun explainCheckActions(listening: Boolean, partial: String): List<SessionAction> =
    if (listening && partial.isNotBlank()) {
        listOf(SessionAction.Heard(partial), SessionAction.Check)
    } else {
        listOf(SessionAction.Check)
    }
