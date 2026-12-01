package lt.ekdev.learnunlock.grading

/**
 * A model's grade of an explain-back answer (FR-15, FR-24). It only suggests a rating;
 * the rating Edgar taps is the one recorded. [missingPoints] and [feedback] are model
 * output: data, shown as plain text, never interpreted.
 */
data class Grade(
    val score: Int,
    val suggestedRating: Int,
    val missingPoints: List<String>,
    val feedback: String,
)

/** What asking for a grade came to. */
sealed interface GradeOutcome {
    data class Graded(val grade: Grade) : GradeOutcome

    /** No grade now (offline, rejected, failed, too slow): Edgar rates himself. Carries no detail. */
    data object Unavailable : GradeOutcome
}

/** Grades explain-back answers; the app's is [ApiExplainGrader] (the backend, FR-24). */
interface ExplainGrader {
    /**
     * Grades [text] (sanitized, not blank) given for card [cardId] as review [reviewId];
     * [mode] is `typed` or `spoken`. Never throws except on cancellation.
     */
    suspend fun grade(reviewId: String, cardId: String, text: String, mode: String): GradeOutcome

    companion object {
        /** No grader: every answer is self-rated (tests and the default of `SessionController`). */
        val None: ExplainGrader = object : ExplainGrader {
            override suspend fun grade(reviewId: String, cardId: String, text: String, mode: String) = GradeOutcome.Unavailable
        }
    }
}

/** FR-24's limit on `answer_text`, counted in Unicode code points like Python's `len`. */
const val MAX_GRADE_TEXT_CODE_POINTS = 4_000

/**
 * The first [max] Unicode code points of [text]: a surrogate pair counts as one code point
 * and is never split (a lone surrogate counts as one, as Python counts it).
 */
fun cutCodePoints(text: String, max: Int): String {
    var i = 0
    var count = 0
    while (i < text.length && count < max) {
        val pair = text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
        i += if (pair) 2 else 1
        count++
    }
    return text.substring(0, i)
}
