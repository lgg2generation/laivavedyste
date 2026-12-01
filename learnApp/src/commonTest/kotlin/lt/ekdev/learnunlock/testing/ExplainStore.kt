package lt.ekdev.learnunlock.testing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.local.ServerReview
import lt.ekdev.learnunlock.data.local.StoredCard
import lt.ekdev.learnunlock.data.local.StoredLesson
import lt.ekdev.learnunlock.data.local.StoredTopic
import lt.ekdev.learnunlock.data.local.inMemoryDriver
import lt.ekdev.learnunlock.domain.fsrs.CardState
import lt.ekdev.learnunlock.domain.fsrs.FsrsCard
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.grading.ExplainGrader
import lt.ekdev.learnunlock.grading.GradeOutcome

/**
 * FR-15's **explain store**: topic T; active lesson X (text body `# X`), reviewed before
 * today, with one `explain_back` card e1 in state review, due 2026-12-01T05:00Z. The clock
 * of its scenarios starts at 2026-12-01T06:00:00Z.
 */
object ExplainStore {
    const val E1 = "e1"
    val now: Instant = Instant.parse("2026-12-01T06:00:00Z")
    private const val CREATED = "2026-11-01T10:00:00Z"

    val topics = listOf(StoredTopic("T", "t", "T", "phase", 0, CREATED, CREATED))
    val lessons = listOf(
        StoredLesson("X", "T", "text", "Lesson X", "# X", null, null, null, null, LessonStatus.ACTIVE, 0, CREATED, CREATED),
    )
    val cards = listOf(
        StoredCard(
            E1, "X", "explain_back", "Explain RAG.", "Retrieve documents; add them to the prompt; generate.", "See lesson X", null,
            FsrsCard(CardState.REVIEW, null, 10.0, 5.0, Instant.parse("2026-12-01T05:00:00Z"), Instant.parse("2026-11-20T06:00:00Z"), 4, 0),
            CREATED, CREATED,
        ),
    )
    val history = listOf(
        ServerReview("h-e1", E1, 3, Instant.parse("2026-11-20T06:00:00Z"), 5000, "typed", "a", true, false, "2026-11-20T06:00:01Z"),
    )

    suspend fun fill(store: LocalStore) = store.replaceContent(topics, lessons, cards, history, maxReviews = 20)
}

suspend fun TestScope.explainStore(): LocalStore {
    val store = LocalStore(inMemoryDriver(), StandardTestDispatcher(testScheduler))
    ExplainStore.fill(store)
    return store
}

/**
 * A scripted grader: records every call and answers it with [reply]; by default a call
 * waits until the test calls [answer] (a grader that has not answered yet).
 */
class FakeExplainGrader(
    private val ignoreCancel: Boolean = false,
    private val reply: (suspend (Call) -> GradeOutcome)? = null,
) : ExplainGrader {
    data class Call(val reviewId: String, val cardId: String, val text: String, val mode: String)

    val calls = mutableListOf<Call>()
    private val waiting = mutableMapOf<String, CompletableDeferred<GradeOutcome>>()

    override suspend fun grade(reviewId: String, cardId: String, text: String, mode: String): GradeOutcome {
        val call = Call(reviewId, cardId, text, mode)
        calls += call
        reply?.let { return it(call) }
        val d = CompletableDeferred<GradeOutcome>()
        waiting[reviewId] = d
        return if (ignoreCancel) withContext(NonCancellable) { d.await() } else d.await()
    }

    /** Lets the waiting call for [reviewId] return [outcome]. */
    fun answer(reviewId: String, outcome: GradeOutcome) {
        waiting.remove(reviewId)?.complete(outcome)
    }

    /** Ends every waiting call (so the test scope can finish). */
    fun answerAll(outcome: GradeOutcome = GradeOutcome.Unavailable) {
        waiting.keys.toList().forEach { answer(it, outcome) }
    }
}
