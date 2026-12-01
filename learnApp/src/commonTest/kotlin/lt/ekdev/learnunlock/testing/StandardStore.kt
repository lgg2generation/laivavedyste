package lt.ekdev.learnunlock.testing

import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.local.ServerReview
import lt.ekdev.learnunlock.data.local.StoredCard
import lt.ekdev.learnunlock.data.local.StoredLesson
import lt.ekdev.learnunlock.data.local.StoredTopic
import lt.ekdev.learnunlock.data.local.inMemoryDriver
import lt.ekdev.learnunlock.domain.fsrs.CardState
import lt.ekdev.learnunlock.domain.fsrs.FsrsCard
import lt.ekdev.learnunlock.domain.session.CardKind
import lt.ekdev.learnunlock.domain.session.CardStep
import lt.ekdev.learnunlock.domain.session.LessonPurpose
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.domain.session.SessionPlan
import lt.ekdev.learnunlock.domain.session.SessionState
import lt.ekdev.learnunlock.grading.ExplainGrader
import lt.ekdev.learnunlock.session.SessionAction
import lt.ekdev.learnunlock.session.SessionController
import lt.ekdev.learnunlock.session.SessionMode

/** A clock the test moves. */
class TestClock(var now: Instant) : Clock {
    override fun now(): Instant = now
}

/**
 * The FR-18 **standard store** (as `SessionControllerTest`): topic T; lessons X and Y
 * (every card reviewed before today) and the new lesson L; review cards x1, x2 (X) and y1
 * (Y) due 05:00, 05:30 and 05:40 on 2026-12-01; L's cards l1 (recall) and [L2]
 * (multiple choice), both new. [extraQ] adds cards q1..qn (state review, due
 * 2026-12-05T06:00Z, lesson X); [standardStore] gives every extra card a review on
 * 2026-11-20, as a card in state review has (without it SessionBuilder would take lesson X
 * as today's new lesson).
 */
object StandardStore {
    val vilnius: TimeZone = TimeZone.of("Europe/Vilnius")
    const val L2 = "00000000-0000-4000-8000-000000000012"

    private fun at(minute: Int) = "2026-11-01T10:${minute.toString().padStart(2, '0')}:00Z"

    val topics = listOf(StoredTopic("T", "t", "T", "phase", 0, at(0), at(0)))

    private fun lesson(id: String, position: Int, minute: Int, body: String? = "Body $id") =
        StoredLesson(id, "T", "text", "Lesson $id", body, null, null, null, null, LessonStatus.ACTIVE, position, at(minute), at(minute))

    private fun reviewFsrs(due: String) = FsrsCard(
        CardState.REVIEW, null, 10.0, 5.0, Instant.parse(due), Instant.parse("2026-11-20T06:00:00Z"), 4, 0,
    )

    private val newFsrs = FsrsCard(CardState.NEW, null, null, null, Instant.parse("2026-11-01T10:00:00Z"), null, 0, 0)

    private fun recall(id: String, lessonId: String, fsrs: FsrsCard, minute: Int) =
        StoredCard(id, lessonId, "recall", "Prompt $id", "Answer $id", "Why $id", null, fsrs, at(minute), at(minute))

    val lessons = listOf(lesson("X", 0, 1), lesson("Y", 1, 2), lesson("L", 2, 3, body = "# L\nRead me."))

    val cards = listOf(
        recall("x1", "X", reviewFsrs("2026-12-01T05:00:00Z"), 4),
        recall("x2", "X", reviewFsrs("2026-12-01T05:30:00Z"), 5),
        recall("y1", "Y", reviewFsrs("2026-12-01T05:40:00Z"), 6),
        StoredCard(
            "l1", "L", "recall", "What does RAG stand for?", "Retrieval-augmented generation", "See lesson L", null,
            newFsrs, at(7), at(7),
        ),
        StoredCard(
            L2, "L", "multiple_choice", "Which MCP transport runs a local server?", "stdio", null,
            "[\"stdio\", \"HTTP+SSE\", \"gRPC\"]", newFsrs, at(8), at(8),
        ),
    )

    fun extraQ(n: Int): List<StoredCard> = (1..n).map { recall("q$it", "X", reviewFsrs("2026-12-05T06:00:00Z"), 9) }

    /** A synced review on 2026-11-20 for each card id (state review means reviewed before). */
    fun historyOf(ids: List<String>): List<ServerReview> = ids.map {
        ServerReview("h-$it", it, 3, Instant.parse("2026-11-20T06:00:00Z"), 5000, "typed", "a", true, false, "2026-11-20T06:00:01Z")
    }

    val history = historyOf(listOf("x1", "x2", "y1"))
}

/** A fresh in-memory store with the standard content plus [extra] cards. */
suspend fun TestScope.standardStore(extra: List<StoredCard> = emptyList()): LocalStore {
    val store = LocalStore(inMemoryDriver(), StandardTestDispatcher(testScheduler))
    store.replaceContent(StandardStore.topics, StandardStore.lessons, StandardStore.cards + extra, StandardStore.history + StandardStore.historyOf(extra.map { it.id }), maxReviews = 20)
    return store
}

/**
 * Drives a [SessionController] like Edgar: recall cards typed ([typedFor] gives the text,
 * null for nothing typed), revealed 5 s after shown and rated Good; multiple choice picked
 * right 5 s after shown, then Continue; a new lesson is read. [existing] drives a
 * controller built elsewhere (the app's).
 */
class SessionDriver(
    private val scope: TestScope,
    val store: LocalStore,
    private val clock: TestClock,
    mode: SessionMode = SessionMode.Daily,
    onRecorded: () -> Unit = {},
    existing: SessionController? = null,
    grader: ExplainGrader = ExplainGrader.None,
) {
    val controller = existing ?: SessionController(store, clock, StandardStore.vilnius, scope, mode, onRecorded, grader)

    val state: SessionState get() = controller.state.value

    fun open() {
        controller.open()
        scope.advanceUntilIdle()
    }

    fun send(action: SessionAction) {
        controller.send(action)
        scope.advanceUntilIdle()
    }

    private fun after(d: Duration, action: SessionAction) {
        clock.now += d
        send(action)
    }

    /** Answers the card on screen. */
    fun answer(text: String? = "x") {
        val card = assertIs<SessionState.Card>(state, "expected a card, was $state")
        when (card.card.kind) {
            CardKind.Recall -> {
                if (text != null) send(SessionAction.Type(text))
                after(5.seconds, SessionAction.Reveal)
                send(SessionAction.Rate(3))
            }
            is CardKind.Choice -> {
                after(5.seconds, SessionAction.Pick(assertNotNull(card.card.answer)))
                send(SessionAction.Continue)
            }
            CardKind.Explain -> {
                if (text != null) send(SessionAction.Type(text))
                after(5.seconds, SessionAction.Check)
                if ((state as? SessionState.Card)?.step is CardStep.Grading) send(SessionAction.RateMyself)
                send(SessionAction.Rate(3))
            }
        }
    }

    /** Opens and answers everything until complete; returns the card ids in the order shown. */
    fun runToEnd(typedFor: (String) -> String? = { "x" }): List<String> {
        open()
        val seen = mutableListOf<String>()
        var guard = 0
        while (state !is SessionState.Complete) {
            check(++guard < 50) { "session does not end: $state" }
            when (val s = state) {
                is SessionState.Card -> {
                    seen += s.card.id
                    answer(typedFor(s.card.id))
                }
                is SessionState.Lesson -> send(
                    if (s.purpose == LessonPurpose.NewLesson) SessionAction.LessonRead else SessionAction.CloseLesson,
                )
                else -> error("unexpected $s")
            }
        }
        return seen
    }

    suspend fun plan(key: String): SessionPlan? = SessionPlan.decode(store.metaValue(key))
}
