package lt.ekdev.learnunlock.domain.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import lt.ekdev.learnunlock.text.Strings

/** FR-18: answer text, durations, option order and the home card summary. */
class AnswersTest {

    @Test
    fun fr18_answerTextIsMadeSafeToSend() {
        assertEquals("ab", sanitizeAnswerText("  a\u0000b  "))
        val long = "x".repeat(25_000)
        assertEquals(long.substring(0, 20_000), sanitizeAnswerText(long))
        assertNull(sanitizeAnswerText("   "))
        assertNull(sanitizeAnswerText("\u0000"))
        // Never cut a surrogate pair in half.
        val emoji = "x".repeat(19_999) + "😀"
        assertEquals("x".repeat(19_999), sanitizeAnswerText(emoji))
    }

    @Test
    fun fr18_durationIsClampedToWhatTheBackendAccepts() {
        assertEquals(0L, clampDurationMs(-5))
        assertEquals(5250L, clampDurationMs(5250))
        assertEquals(86_400_000L, clampDurationMs(90_000_000))
    }

    @Test
    fun fr18_fnv1aTestVectors() {
        assertEquals(0x811c9dc5u, fnv1a32(""))
        assertEquals(0xe40c292cu, fnv1a32("a"))
    }

    @Test
    fun fr18_multipleChoiceOptionOrder() {
        val card = "00000000-0000-4000-8000-000000000012"
        val options = listOf("stdio", "HTTP+SSE", "gRPC")

        assertEquals(listOf("HTTP+SSE", "stdio", "gRPC"), optionOrder(card, options, "2026-12-01"))
        assertEquals(listOf("gRPC", "stdio", "HTTP+SSE"), optionOrder(card, options, "2026-12-02"))
        assertEquals(3, choiceRating("stdio", "stdio"))
        assertEquals(1, choiceRating("gRPC", "stdio"))
    }

    @Test
    fun fr18_homeCardSummary() {
        val notStarted = sessionSummaryLines(SessionSummary.NotStarted(3, "Context windows"))
        assertEquals(listOf(Strings.sessionSummaryNotStarted + " 3", Strings.syncNewLesson + " Context windows"), notStarted)

        val inProgress = sessionSummaryLines(SessionSummary.InProgress(2, 5))
        assertEquals(listOf(Strings.sessionSummaryInProgress + " 2 / 5"), inProgress)

        assertEquals(listOf(Strings.sessionSummaryDone), sessionSummaryLines(SessionSummary.Done(nothingToLearn = false)))
        assertEquals(
            listOf(Strings.sessionSummaryDone, Strings.sessionNothingToLearn),
            sessionSummaryLines(SessionSummary.Done(nothingToLearn = true)),
        )
        assertEquals(
            listOf(Strings.sessionSummaryNotStarted + " 0", Strings.syncNewLesson + " " + Strings.syncNoNewLesson),
            sessionSummaryLines(SessionSummary.NotStarted(0, null)),
        )
        assertEquals(Strings.sessionStart, sessionButtonLabel(SessionSummary.NotStarted(3, null)))
        assertEquals(Strings.sessionContinue, sessionButtonLabel(SessionSummary.InProgress(2, 5)))
        assertEquals(Strings.sessionReview, sessionButtonLabel(SessionSummary.Done(nothingToLearn = false)))
    }
}
