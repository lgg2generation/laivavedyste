package lt.ekdev.learnunlock.grading

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import lt.ekdev.learnunlock.data.local.isUuidV4
import lt.ekdev.learnunlock.data.remote.ApiOutcome
import lt.ekdev.learnunlock.data.remote.GradeDto
import lt.ekdev.learnunlock.data.remote.GradeRequestDto
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.settings.CredentialStore

/**
 * Grades through the backend (FR-15, FR-24; `add-explain-it-back` design §3): one
 * `POST /grades`, then `GET /grades/{review_id}` every [pollMs] until the grade is done or
 * failed or [limitMs] have passed since the POST was sent. Anything unexpected — no
 * credentials, a network error, a status other than 200/202, a failed or malformed grade,
 * the time limit — is [GradeOutcome.Unavailable], without retrying and without keeping
 * any exception text (it could hold the URL or token).
 */
class ApiExplainGrader(
    private val api: LearnApi,
    private val credentials: CredentialStore,
    private val pollMs: Long = 1_000,
    private val limitMs: Long = 30_000,
) : ExplainGrader {

    override suspend fun grade(reviewId: String, cardId: String, text: String, mode: String): GradeOutcome {
        // The id goes into the GET path: only a lowercase v4 UUID (as the controller draws) is sent.
        if (!isUuidV4(reviewId)) return GradeOutcome.Unavailable
        val creds = try {
            credentials.load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return GradeOutcome.Unavailable
        val request = GradeRequestDto(reviewId, cardId, cutCodePoints(text, MAX_GRADE_TEXT_CODE_POINTS), mode)
        return try {
            withTimeoutOrNull(limitMs) {
                var grade = api.postGrade(creds, request).okGrade(reviewId, cardId) ?: return@withTimeoutOrNull GradeOutcome.Unavailable
                while (grade.status == STATUS_PENDING || grade.status == STATUS_GRADING) {
                    delay(pollMs)
                    grade = api.getGrade(creds, reviewId).okGrade(reviewId, cardId) ?: return@withTimeoutOrNull GradeOutcome.Unavailable
                }
                outcomeOf(grade)
            } ?: GradeOutcome.Unavailable
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            GradeOutcome.Unavailable
        }
    }

    // 200 or 202 with a grade of this very answer; anything else ends the attempt.
    private fun ApiOutcome<GradeDto>.okGrade(reviewId: String, cardId: String): GradeDto? {
        val outcome = this
        if (outcome !is ApiOutcome.Ok || (outcome.status != 200 && outcome.status != 202)) return null
        val dto = outcome.value
        return dto.takeIf { it.reviewId == reviewId && it.cardId == cardId }
    }

    companion object {
        private const val STATUS_PENDING = "pending"
        private const val STATUS_GRADING = "grading"
        private const val STATUS_DONE = "done"

        /** At most this many missing points, each at most [MAX_POINT_CHARS]; feedback at most [MAX_FEEDBACK_CHARS]. */
        const val MAX_POINTS = 10
        const val MAX_POINT_CHARS = 300
        const val MAX_FEEDBACK_CHARS = 1_000

        /** A `done` grade with a 0–3 score, `suggested_rating = score + 1` and its texts → Graded; anything else Unavailable. */
        internal fun outcomeOf(dto: GradeDto): GradeOutcome {
            val score = dto.score
            val points = dto.missingPoints
            val feedback = dto.feedback
            if (dto.status != STATUS_DONE || score == null || score !in 0..3 || dto.suggestedRating != score + 1 ||
                points == null || feedback == null
            ) {
                return GradeOutcome.Unavailable
            }
            return GradeOutcome.Graded(
                Grade(
                    score = score,
                    suggestedRating = score + 1,
                    missingPoints = points.asSequence()
                        .map { plainGradeText(it, MAX_POINT_CHARS) }
                        .filter { it.isNotEmpty() }
                        .take(MAX_POINTS)
                        .toList(),
                    feedback = plainGradeText(feedback, MAX_FEEDBACK_CHARS),
                ),
            )
        }
    }
}

/**
 * Model output as one line of plain text (SEC-01: data, never markup): control characters
 * and line breaks become spaces, format characters (bidirectional controls, zero-width,
 * tags) are dropped, runs of spaces collapse, and the result is cut to [max] code points.
 */
fun plainGradeText(text: String, max: Int): String {
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val pair = c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
        when {
            pair -> {
                val cp = 0x10000 + ((c.code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00)
                if (!isSupplementaryFormat(cp)) out.append(c).append(text[i + 1])
                i += 2
                continue
            }
            c.isSurrogate() -> Unit // a lone surrogate is dropped
            c.category == CharCategory.FORMAT -> Unit
            c.category == CharCategory.CONTROL || c.isWhitespace() -> if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
            else -> out.append(c)
        }
        i++
    }
    return cutCodePoints(out.toString().trim(), max)
}

/**
 * Supplementary-plane format characters (category Cf), dropped like the BMP ones: Kaithi
 * number signs, Egyptian hieroglyph format controls, shorthand format controls, musical
 * symbol beam/tie controls, and the tag block (U+E0000-E007F).
 */
private fun isSupplementaryFormat(cp: Int): Boolean =
    cp == 0x110BD || cp == 0x110CD || cp in 0x13430..0x1343F || cp in 0x1BCA0..0x1BCA3 ||
        cp in 0x1D173..0x1D17A || cp in 0xE0000..0xE007F
