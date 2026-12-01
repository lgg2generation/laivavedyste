package lt.ekdev.learnunlock.domain.session

/** A plan card as ordering needs it; [isChoice] is `choiceOptions(...) != null`. */
data class PhaseCard(val id: String, val lessonId: String, val isChoice: Boolean)

enum class Phase { REVIEWS, LESSON, LESSON_CARDS, COMPLETE }

/** What the session shows next. */
sealed interface NextItem {
    data class Card(val cardId: String, val phase: Phase) : NextItem
    data class Lesson(val lessonId: String) : NextItem
}

/**
 * Where today's [plan] stands, replayed from the stored review rows (FR-18,
 * `add-session-screen` design §3) — the contract the daily gate (#7) reads.
 *
 * [reviewQueue] and [lessonCardQueue] are the unsettled cards of each phase in display
 * order; counts are of distinct plan cards (requeues do not change [totalCount]).
 */
data class SessionProgress(
    val plan: SessionPlan,
    val reviewQueue: List<String>,
    val lessonCardQueue: List<String>,
    /** The plan's lesson is marked read or no longer in the store. */
    val lessonRead: Boolean,
    val reviewsSettled: Int,
    val reviewsTotal: Int,
    val lessonCardsSettled: Int,
    val lessonCardsTotal: Int,
    val isComplete: Boolean,
) {
    val settledCount: Int get() = reviewsSettled + lessonCardsSettled
    val totalCount: Int get() = reviewsTotal + lessonCardsTotal

    /** The lesson must be read before its cards: it has cards today and is not read. */
    val lessonPending: Boolean get() = plan.lessonId != null && plan.lessonCardIds.isNotEmpty() && !lessonRead

    val phase: Phase
        get() = when {
            isComplete -> Phase.COMPLETE
            reviewQueue.isNotEmpty() -> Phase.REVIEWS
            lessonPending -> Phase.LESSON
            else -> Phase.LESSON_CARDS
        }

    /** The first unsettled review, else the unread lesson, else the first unsettled lesson card; null when complete. */
    fun next(): NextItem? {
        if (isComplete) return null
        reviewQueue.firstOrNull()?.let { return NextItem.Card(it, Phase.REVIEWS) }
        val lesson = plan.lessonId
        if (lesson != null && lessonPending) return NextItem.Lesson(lesson)
        lessonCardQueue.firstOrNull()?.let { return NextItem.Card(it, Phase.LESSON_CARDS) }
        return null
    }

    companion object {
        /** Answers per card per session after which it is settled whatever the ratings. */
        const val MAX_ANSWERS_PER_CARD = 3

        /**
         * [cards] are the cards the store holds, [lessonIds] the lessons it holds (any
         * status), [answers] all review rows. Counted answers are queued or synced rows at
         * or after the plan's start.
         */
        fun of(
            plan: SessionPlan,
            cards: Map<String, PhaseCard>,
            lessonIds: Set<String>,
            answers: List<SnapshotReview>,
        ): SessionProgress {
            val planIds = HashSet<String>().apply {
                addAll(plan.reviewCardIds)
                addAll(plan.lessonCardIds)
            }
            val counted = answers
                .filter {
                    it.cardId in planIds &&
                        it.syncState != SyncState.REJECTED &&
                        it.reviewedAt.toEpochMilliseconds() >= plan.startedAtMs
                }
                .sortedWith(compareBy<SnapshotReview>({ it.reviewedAt }, { it.id }))
                .groupBy { it.cardId }

            fun settled(id: String): Boolean {
                if (id !in cards) return true // removed by a sync: it cannot be answered
                val rows = counted[id] ?: return false
                return rows.last().rating >= 2 || rows.size >= MAX_ANSWERS_PER_CARD
            }

            val reviewIds = plan.reviewCardIds.distinct()
            val lessonCardIds = plan.lessonCardIds.distinct().filter { it !in reviewIds }
            val lessonRead = plan.lessonReadAtMs != null || (plan.lessonId != null && plan.lessonId !in lessonIds)
            val reviewQueue = orderPhase(reviewIds, cards, counted, ::settled)
            val lessonQueue = orderPhase(lessonCardIds, cards, counted, ::settled)
            val reviewsSettled = reviewIds.count(::settled)
            val lessonSettled = lessonCardIds.count(::settled)
            val computedComplete = reviewsSettled == reviewIds.size &&
                (lessonCardIds.isEmpty() || lessonRead) &&
                lessonSettled == lessonCardIds.size
            return SessionProgress(
                plan = plan,
                reviewQueue = reviewQueue,
                lessonCardQueue = lessonQueue,
                lessonRead = lessonRead,
                reviewsSettled = reviewsSettled,
                reviewsTotal = reviewIds.size,
                lessonCardsSettled = lessonSettled,
                lessonCardsTotal = lessonCardIds.size,
                isComplete = plan.completedAtMs != null || computedComplete,
            )
        }

        /** [of] from one store snapshot; multiple choice by [choiceOptions]. */
        fun of(plan: SessionPlan, snapshot: SessionSnapshot): SessionProgress = of(
            plan = plan,
            cards = snapshot.cards.associate {
                it.id to PhaseCard(it.id, it.lessonId, choiceOptions(it.type, it.optionsJson, it.answer) != null)
            },
            lessonIds = snapshot.lessons.mapTo(HashSet()) { it.id },
            answers = snapshot.reviews,
        )

        /**
         * Display order of one phase's unsettled cards: never-answered cards first,
         * multiple choice before recall, each group interleaved by lesson (computed over
         * every card of the phase, so the order does not shift as cards are answered);
         * then cards whose latest answer was Again, oldest answer first.
         */
        internal fun orderPhase(
            ids: List<String>,
            cards: Map<String, PhaseCard>,
            counted: Map<String, List<SnapshotReview>>,
            settled: (String) -> Boolean,
        ): List<String> {
            val held = ids.mapNotNull { cards[it] }
            val interleaved = interleaveByLesson(held.filter { it.isChoice }) + interleaveByLesson(held.filter { !it.isChoice })
            val fresh = interleaved.filter { counted[it] == null && !settled(it) }
            val again = held
                .map { it.id }
                .filter { counted[it] != null && !settled(it) }
                .sortedWith(compareBy({ counted.getValue(it).last().reviewedAt }, { counted.getValue(it).last().id }))
            return fresh + again
        }

        /** Round-robin by lesson: lessons in the order of their first card, list order inside a lesson. */
        internal fun interleaveByLesson(cards: List<PhaseCard>): List<String> {
            val byLesson = LinkedHashMap<String, ArrayDeque<String>>()
            for (card in cards) byLesson.getOrPut(card.lessonId) { ArrayDeque() }.addLast(card.id)
            val out = ArrayList<String>(cards.size)
            while (out.size < cards.size) {
                for (queue in byLesson.values) {
                    queue.removeFirstOrNull()?.let { out += it }
                }
            }
            return out
        }
    }
}
