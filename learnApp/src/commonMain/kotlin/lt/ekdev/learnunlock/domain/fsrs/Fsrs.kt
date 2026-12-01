package lt.ekdev.learnunlock.domain.fsrs

import kotlin.math.E
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.Instant

/** A card's scheduling state, stored and sent as its [wire] name. */
enum class CardState(val wire: String) {
    NEW("new"),
    LEARNING("learning"),
    REVIEW("review"),
    RELEARNING("relearning");

    companion object {
        /** @throws IllegalArgumentException for a name that is not a state. */
        fun fromWire(name: String): CardState =
            entries.firstOrNull { it.wire == name }
                ?: throw IllegalArgumentException("unknown card state '$name'")
    }
}

/** The FSRS fields of one card, as the backend stores them (FR-02). */
data class FsrsCard(
    val state: CardState,
    val step: Int?,
    val stability: Double?,
    val difficulty: Double?,
    val due: Instant,
    val lastReview: Instant?,
    val reps: Int,
    val lapses: Int,
)

/**
 * FSRS-6 scheduler: a Kotlin port of the backend's `learn_backend.scheduler`
 * (a stdlib port of py-fsrs 6.3.4, fuzzing off). Follows the port rules of
 * change `add-fsrs-scheduling` `design.md` §1 and is checked against the shared
 * fixture `backend/tests/fixtures/fsrs_cases.json` (FR-10).
 */
object Fsrs {
    const val REFERENCE_VERSION = "6.3.4"

    val PARAMETERS: List<Double> = listOf(
        0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796,
        1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542,
    )
    const val DESIRED_RETENTION = 0.9
    val LEARNING_STEPS: List<Duration> = listOf(1.minutes, 10.minutes)
    val RELEARNING_STEPS: List<Duration> = listOf(10.minutes)
    const val MAXIMUM_INTERVAL_DAYS = 36500

    const val AGAIN = 1
    const val HARD = 2
    const val GOOD = 3
    const val EASY = 4

    private const val STABILITY_MIN = 0.001
    private const val MIN_DIFFICULTY = 1.0
    private const val MAX_DIFFICULTY = 10.0
    private const val DAY_MS = 86_400_000L

    private val w = PARAMETERS
    private val DECAY = -w[20]
    private val FACTOR = 0.9.pow(1 / DECAY) - 1

    /**
     * Applies one review with [rating] (1 Again … 4 Easy) at [reviewedAt].
     *
     * @throws IllegalArgumentException for a rating outside 1..4 or a card whose
     *   fields contradict its state (as the backend's `ValueError`).
     */
    fun reviewCard(card: FsrsCard, rating: Int, reviewedAt: Instant): FsrsCard {
        require(rating in AGAIN..EASY) { "rating must be 1, 2, 3 or 4, was $rating" }
        val now = reviewedAt

        val state = if (card.state == CardState.NEW) CardState.LEARNING else card.state
        val step = if (card.state == CardState.NEW) 0 else card.step
        var stability = card.stability
        var difficulty = card.difficulty
        val lastReview = card.lastReview
        // Whole 24-hour periods, floored like Python's timedelta.days (also when negative).
        val daysSince = lastReview?.let { (now - it).inWholeMilliseconds.floorDiv(DAY_MS) }

        if (stability == null || difficulty == null) {
            require(state == CardState.LEARNING) { "a ${state.wire} card needs stability and difficulty" }
            stability = initialStability(rating)
            difficulty = initialDifficulty(rating, clamp = true)
        } else if (daysSince != null && daysSince < 1) {
            stability = shortTermStability(stability, rating)
            difficulty = nextDifficulty(difficulty, rating)
        } else {
            requireNotNull(lastReview) { "a card with stability needs last_review" }
            val r = retrievability(stability, lastReview, now)
            stability = nextStability(difficulty, stability, r, rating)
            difficulty = nextDifficulty(difficulty, rating)
        }

        val newState: CardState
        val newStep: Int?
        val interval: Duration
        if (state == CardState.REVIEW) {
            if (rating == AGAIN && RELEARNING_STEPS.isNotEmpty()) {
                newState = CardState.RELEARNING
                newStep = 0
                interval = RELEARNING_STEPS[0]
            } else {
                newState = CardState.REVIEW
                newStep = null
                interval = nextIntervalDays(stability).days
            }
        } else {
            requireNotNull(step) { "a ${state.wire} card needs a step" }
            require(step >= 0) { "step must be >= 0, was $step" }
            val steps = if (state == CardState.LEARNING) LEARNING_STEPS else RELEARNING_STEPS
            val t = stepTransition(steps, step, rating, stability)
            newState = t.graduated ?: state
            newStep = t.step
            interval = t.interval
        }

        return card.copy(
            state = newState,
            step = newStep,
            stability = stability,
            difficulty = difficulty,
            due = now + interval,
            lastReview = now,
            reps = card.reps + 1,
            lapses = card.lapses + if (card.state == CardState.REVIEW && rating == AGAIN) 1 else 0,
        )
    }

    /** Interval in days before rounding. */
    fun rawIntervalDays(stability: Double): Double =
        (stability / FACTOR) * (DESIRED_RETENTION.pow(1 / DECAY) - 1)

    private fun clampStability(stability: Double): Double = max(stability, STABILITY_MIN)

    private fun clampDifficulty(difficulty: Double): Double =
        min(max(difficulty, MIN_DIFFICULTY), MAX_DIFFICULTY)

    private fun initialStability(rating: Int): Double = clampStability(w[rating - 1])

    private fun initialDifficulty(rating: Int, clamp: Boolean): Double {
        val difficulty = w[4] - E.pow(w[5] * (rating - 1)) + 1
        return if (clamp) clampDifficulty(difficulty) else difficulty
    }

    private fun nextDifficulty(difficulty: Double, rating: Int): Double {
        val deltaDifficulty = -(w[6] * (rating - 3))
        val damped = difficulty + (10.0 - difficulty) * deltaDifficulty / 9.0
        val easy = initialDifficulty(EASY, clamp = false)
        return clampDifficulty(w[7] * easy + (1 - w[7]) * damped)
    }

    private fun shortTermStability(stability: Double, rating: Int): Double {
        var increase = E.pow(w[17] * (rating - 3 + w[18])) * stability.pow(-w[19])
        if (rating == HARD || rating == GOOD || rating == EASY) increase = max(increase, 1.0)
        return clampStability(stability * increase)
    }

    private fun nextForgetStability(difficulty: Double, stability: Double, retrievability: Double): Double {
        val longTerm = w[11] *
            difficulty.pow(-w[12]) *
            ((stability + 1).pow(w[13]) - 1) *
            E.pow((1 - retrievability) * w[14])
        val shortTerm = stability / E.pow(w[17] * w[18])
        return min(longTerm, shortTerm)
    }

    private fun nextRecallStability(
        difficulty: Double,
        stability: Double,
        retrievability: Double,
        rating: Int,
    ): Double {
        val hardPenalty = if (rating == HARD) w[15] else 1.0
        val easyBonus = if (rating == EASY) w[16] else 1.0
        return stability * (
            1 +
                E.pow(w[8]) *
                (11 - difficulty) *
                stability.pow(-w[9]) *
                (E.pow((1 - retrievability) * w[10]) - 1) *
                hardPenalty *
                easyBonus
            )
    }

    private fun nextStability(difficulty: Double, stability: Double, retrievability: Double, rating: Int): Double {
        val result = if (rating == AGAIN) {
            nextForgetStability(difficulty, stability, retrievability)
        } else {
            nextRecallStability(difficulty, stability, retrievability, rating)
        }
        return clampStability(result)
    }

    private fun retrievability(stability: Double, lastReview: Instant, now: Instant): Double {
        val elapsedDays = max(0L, (now - lastReview).inWholeMilliseconds.floorDiv(DAY_MS))
        return (1 + FACTOR * elapsedDays / stability).pow(DECAY)
    }

    // kotlin.math.round is round-half-even like Python's round(): 4.5 -> 4.
    private fun nextIntervalDays(stability: Double): Int =
        min(max(round(rawIntervalDays(stability)).toInt(), 1), MAXIMUM_INTERVAL_DAYS)

    private fun hardStep(steps: List<Duration>, step: Int): Duration = when {
        step == 0 && steps.size == 1 -> steps[0] * 1.5
        step == 0 && steps.size >= 2 -> (steps[0] + steps[1]) / 2.0
        else -> steps[step]
    }

    private class Transition(val graduated: CardState?, val step: Int?, val interval: Duration)

    private fun stepTransition(steps: List<Duration>, step: Int, rating: Int, stability: Double): Transition {
        val graduate = Transition(CardState.REVIEW, null, nextIntervalDays(stability).days)
        if (steps.isEmpty() || (step >= steps.size && rating != AGAIN)) return graduate
        return when (rating) {
            AGAIN -> Transition(null, 0, steps[0])
            HARD -> Transition(null, step, hardStep(steps, step))
            GOOD -> if (step + 1 == steps.size) graduate else Transition(null, step + 1, steps[step + 1])
            else -> graduate
        }
    }
}
