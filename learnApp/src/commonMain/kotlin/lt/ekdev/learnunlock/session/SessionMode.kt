package lt.ekdev.learnunlock.session

import lt.ekdev.learnunlock.domain.blocker.PRACTICE_ROUND_SIZE
import lt.ekdev.learnunlock.domain.session.SessionPlan

/**
 * Which plan a [SessionController] runs (`add-daily-gate-blocker` design §6). Every mode has
 * the same card steps, recording and sync; only where the plan comes from and where it is
 * stored differ. `progressToday()` always reads the daily plan.
 */
sealed interface SessionMode {
    /** Meta key of the mode's plan. */
    val metaKey: String

    /** Today's session (FR-18): built by `SessionBuilder`, extended the same day. */
    data object Daily : SessionMode {
        override val metaKey: String = SessionPlan.META_KEY
    }

    /** Top-ups after the gate (FR-06): [size] cards from `PracticePicker`, never extended. */
    data class Practice(val size: Int = PRACTICE_ROUND_SIZE) : SessionMode {
        override val metaKey: String = PRACTICE_META_KEY
    }

    /** Today's plan cards still lacking a real answer (FR-05): from `RedoPicker`, never extended. */
    data object Redo : SessionMode {
        override val metaKey: String = REDO_META_KEY
    }

    companion object {
        const val PRACTICE_META_KEY = "practice_plan"
        const val REDO_META_KEY = "redo_plan"
    }
}
