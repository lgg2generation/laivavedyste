package lt.ekdev.learnunlock.data.local

import app.cash.sqldelight.db.SqlDriver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.db.Card
import lt.ekdev.learnunlock.db.LearnDatabase
import lt.ekdev.learnunlock.db.Review
import lt.ekdev.learnunlock.domain.blocker.EmergencyUnlock
import lt.ekdev.learnunlock.domain.fsrs.CardState
import lt.ekdev.learnunlock.domain.fsrs.Fsrs
import lt.ekdev.learnunlock.domain.fsrs.FsrsCard
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.domain.session.SessionSnapshot
import lt.ekdev.learnunlock.domain.session.SnapshotCard
import lt.ekdev.learnunlock.domain.session.SnapshotLesson
import lt.ekdev.learnunlock.domain.session.SnapshotReview
import lt.ekdev.learnunlock.domain.session.SnapshotTopic
import lt.ekdev.learnunlock.domain.session.SyncState

data class StoredTopic(
    val id: String,
    val slug: String,
    val name: String,
    val kind: String,
    val position: Int,
    val createdAt: String,
    val updatedAt: String,
)

data class StoredLesson(
    val id: String,
    val topicId: String,
    val type: String,
    val title: String,
    val bodyMd: String?,
    val mediaUrl: String?,
    val videoStartS: Int?,
    val videoEndS: Int?,
    val sourceUrl: String?,
    val status: LessonStatus,
    val position: Int,
    val createdAt: String,
    val updatedAt: String,
)

/** A card's content and FSRS state. The backend's `options` list is kept as JSON text. */
data class StoredCard(
    val id: String,
    val lessonId: String,
    val type: String,
    val prompt: String,
    val answer: String?,
    val explanation: String?,
    val optionsJson: String?,
    val fsrs: FsrsCard,
    val createdAt: String,
    val updatedAt: String,
)

/** A review row as the backend returns it (`ReviewOut`). */
data class ServerReview(
    val id: String,
    val cardId: String,
    val rating: Int,
    val reviewedAt: Instant,
    val durationMs: Long,
    val answerMode: String?,
    val answerText: String?,
    val applied: Boolean,
    val tooFast: Boolean,
    val createdAt: String,
)

/** A local review row. [localSeq] orders the upload queue; [createdAt] is null until synced. */
data class StoredReview(
    val id: String,
    val cardId: String,
    val rating: Int,
    val reviewedAt: Instant,
    val durationMs: Long,
    val answerMode: String?,
    val answerText: String?,
    val applied: Boolean,
    val tooFast: Boolean,
    val createdAt: String?,
    val syncState: SyncState,
    val localSeq: Long?,
    /** `"<status> <code>"`, e.g. `"409 id_conflict"`, for a rejected row. */
    val rejectReason: String?,
)

data class StoredStatus(val queued: Int, val rejected: Int)

/**
 * The app's local copy of content, FSRS state and review rows (FR-10). Reviews are
 * scheduled on the device with [Fsrs] and queued for upload; the sync (FR-19) applies
 * what the backend returns through [markSynced], [markRejected], [applyServerCard] and
 * [replaceContent]. Every function runs on [dispatcher].
 */
class LocalStore(driver: SqlDriver, private val dispatcher: CoroutineDispatcher) {

    private val db = LearnDatabase(driver)
    private val content = db.contentQueries
    private val reviews = db.reviewQueries
    private val meta = db.metaQueries
    private val unlocks = db.unlockQueries

    /**
     * Records an answer to card [cardId] at [reviewedAt] (truncated to whole milliseconds):
     * schedules the card on the device and queues the review. A review earlier than the
     * card's last review is stored with `applied` false and leaves the card alone.
     *
     * @param id the review's id when the caller drew it (FR-15); null draws a new one.
     * @return the review's version-4 UUID.
     * @throws IllegalArgumentException if the store has no card [cardId], [rating] is outside 1..4,
     *   or [id] is not a lowercase version-4 UUID or is already stored (nothing is written).
     */
    suspend fun recordReview(
        cardId: String,
        rating: Int,
        reviewedAt: Instant,
        durationMs: Long,
        answerMode: String? = null,
        answerText: String? = null,
        id: String? = null,
    ): String = withContext(dispatcher) {
        require(rating in Fsrs.AGAIN..Fsrs.EASY) { "rating must be 1, 2, 3 or 4, was $rating" }
        // A caller-supplied id (FR-15: the explain answer's grade id) must be a lowercase v4 UUID.
        require(id == null || UUID_V4.matches(id)) { "review id is not a lowercase version-4 UUID" }
        val at = Instant.fromEpochMilliseconds(reviewedAt.toEpochMilliseconds())
        val reviewId = id ?: randomUuidV4()
        db.transaction {
            if (id != null && reviews.reviewById(id).executeAsOneOrNull() != null) {
                throw IllegalArgumentException("review id already stored")
            }
            val card = content.cardById(cardId).executeAsOneOrNull()
                ?: throw IllegalArgumentException("unknown card $cardId")
            val applied = applyReview(card.toFsrs(), cardId, rating, at)
            val seq = reviews.nextLocalSeq().executeAsOneOrNull() ?: 1L
            reviews.insertQueued(
                id = reviewId,
                card_id = cardId,
                rating = rating.toLong(),
                reviewed_at = at.toEpochMilliseconds(),
                duration_ms = durationMs,
                answer_mode = answerMode,
                answer_text = answerText,
                applied = applied.toLong(),
                too_fast = (durationMs < MIN_COUNTED_DURATION_MS).toLong(),
                local_seq = seq,
            )
        }
        reviewId
    }

    /** Reviews waiting for upload, in the order they were recorded. */
    suspend fun queued(): List<StoredReview> = withContext(dispatcher) {
        reviews.queued().executeAsList().map { it.toStored() }
    }

    /** One review row, or null. */
    suspend fun review(id: String): StoredReview? = withContext(dispatcher) {
        reviews.reviewById(id).executeAsOneOrNull()?.toStored()
    }

    /** All topics, in no particular order. */
    suspend fun topics(): List<StoredTopic> = withContext(dispatcher) {
        content.allTopics().executeAsList().map {
            StoredTopic(it.id, it.slug, it.name, it.kind, it.position.toInt(), it.created_at, it.updated_at)
        }
    }

    /** One card, or null. */
    suspend fun card(id: String): StoredCard? = withContext(dispatcher) {
        content.cardById(id).executeAsOneOrNull()?.toStored()
    }

    /**
     * The backend accepted queued review `server.id`: only that row changes (sync state,
     * the server's `applied`, `too_fast` and `created_at`); the card is left as it is. A
     * row that is not queued is left alone (a rejected row is settled only by a pull,
     * see [replaceContent]).
     */
    suspend fun markSynced(server: ServerReview) {
        withContext(dispatcher) {
            reviews.markSynced(
                applied = server.applied.toLong(),
                too_fast = server.tooFast.toLong(),
                created_at = server.createdAt,
                id = server.id,
            )
        }
    }

    /**
     * The backend accepted queued review `server.id` and returned [card]: [markSynced] and
     * [applyServerCard] in one transaction, so a crash between them cannot leave the
     * review synced while its card still shows the local state.
     */
    suspend fun applyAccepted(server: ServerReview, card: StoredCard) {
        withContext(dispatcher) {
            db.transaction {
                reviews.markSynced(
                    applied = server.applied.toLong(),
                    too_fast = server.tooFast.toLong(),
                    created_at = server.createdAt,
                    id = server.id,
                )
                writeCard(card, replace = true)
                replayQueued(card.id, card.fsrs)
            }
        }
    }

    /** The backend refused queued review [id] with [reason] (`"409 id_conflict"`); it leaves the queue. */
    suspend fun markRejected(id: String, reason: String) {
        withContext(dispatcher) { reviews.markRejected(reject_reason = reason, id = id) }
    }

    /**
     * Server wins, then replay: writes the backend's [card] and re-applies the card's
     * still-queued reviews in recorded order, so the card shows what the backend will
     * compute once they arrive.
     */
    suspend fun applyServerCard(card: StoredCard) {
        withContext(dispatcher) {
            db.transaction {
                writeCard(card, replace = true)
                replayQueued(card.id, card.fsrs)
            }
        }
    }

    /**
     * Replaces topics, lessons and cards with the backend's, upserts pulled [reviewRows]
     * as synced (settling a local queued or rejected row with the same id), stores the
     * review limit (null keeps the stored one) and [extraMeta], then replays queued
     * reviews over their cards. All in one transaction: a duplicate id in the pulled
     * content throws and leaves the store as it was.
     *
     * @throws IllegalArgumentException if [reviewRows] repeat an id.
     */
    suspend fun replaceContent(
        topics: List<StoredTopic>,
        lessons: List<StoredLesson>,
        cards: List<StoredCard>,
        reviewRows: List<ServerReview>,
        maxReviews: Int?,
        extraMeta: Map<String, String> = emptyMap(),
    ): Unit = withContext(dispatcher) {
        val repeated = reviewRows.groupBy { it.id }.filterValues { it.size > 1 }.keys
        require(repeated.isEmpty()) { "pulled reviews repeat ids $repeated" }
        db.transaction {
            content.deleteCards()
            content.deleteLessons()
            content.deleteTopics()
            for (t in topics) {
                content.insertTopic(t.id, t.slug, t.name, t.kind, t.position.toLong(), t.createdAt, t.updatedAt)
            }
            for (l in lessons) {
                content.insertLesson(
                    l.id, l.topicId, l.type, l.title, l.bodyMd, l.mediaUrl,
                    l.videoStartS?.toLong(), l.videoEndS?.toLong(), l.sourceUrl,
                    l.status.wire, l.position.toLong(), l.createdAt, l.updatedAt,
                )
            }
            for (c in cards) writeCard(c, replace = false) // plain INSERT: a repeated id throws
            for (r in reviewRows) {
                reviews.upsertPulled(
                    id = r.id,
                    card_id = r.cardId,
                    rating = r.rating.toLong(),
                    reviewed_at = r.reviewedAt.toEpochMilliseconds(),
                    duration_ms = r.durationMs,
                    answer_mode = r.answerMode,
                    answer_text = r.answerText,
                    applied = r.applied.toLong(),
                    too_fast = r.tooFast.toLong(),
                    created_at = r.createdAt,
                )
            }
            if (maxReviews != null) meta.putMeta(SESSION_MAX_REVIEWS_KEY, maxReviews.toString())
            for ((key, value) in extraMeta) meta.putMeta(key, value)
            val byId = cards.associateBy { it.id }
            for (cardId in reviews.queuedCardIds().executeAsList()) {
                val card = byId[cardId] ?: continue // card gone: its queued reviews stay, unused
                replayQueued(cardId, card.fsrs)
            }
        }
    }

    /** What [lt.ekdev.learnunlock.domain.session.SessionBuilder] needs, in one read. */
    suspend fun snapshot(): SessionSnapshot = withContext(dispatcher) {
        db.transactionWithResult { readSnapshot() }
    }

    /** The meta value of [key] and a [snapshot], read in one transaction (the session plan and its rows, FR-18). */
    suspend fun snapshotWithMeta(key: String): Pair<String?, SessionSnapshot> = withContext(dispatcher) {
        db.transactionWithResult { meta.metaValue(key).executeAsOneOrNull() to readSnapshot() }
    }

    // Call inside a transaction.
    private fun readSnapshot(): SessionSnapshot =
        SessionSnapshot(
            topics = content.allTopics().executeAsList().map { SnapshotTopic(it.id, it.position) },
            lessons = content.allLessons().executeAsList().map {
                SnapshotLesson(it.id, it.topic_id, LessonStatus.fromWire(it.status), it.position, Instant.parse(it.created_at))
            },
            cards = content.allCards().executeAsList().map {
                SnapshotCard(
                    id = it.id,
                    lessonId = it.lesson_id,
                    state = CardState.fromWire(it.state),
                    due = Instant.fromEpochMilliseconds(it.due),
                    createdAt = Instant.parse(it.created_at),
                    type = it.type,
                    answer = it.answer,
                    optionsJson = it.options_json,
                )
            },
            reviews = reviews.allReviews().executeAsList().map {
                SnapshotReview(
                    id = it.id,
                    cardId = it.card_id,
                    reviewedAt = Instant.fromEpochMilliseconds(it.reviewed_at),
                    syncState = SyncState.fromWire(it.sync_state),
                    rating = it.rating.toInt(),
                    tooFast = it.too_fast != 0L,
                    answerMode = it.answer_mode,
                    hasAnswerText = !it.answer_text.isNullOrBlank(),
                )
            },
        )

    /** The per-day review limit the last sync stored; [DEFAULT_MAX_REVIEWS] until then. */
    suspend fun sessionMaxReviews(): Int = withContext(dispatcher) {
        meta.metaValue(SESSION_MAX_REVIEWS_KEY).executeAsOneOrNull()?.toIntOrNull() ?: DEFAULT_MAX_REVIEWS
    }

    /** One lesson, or null. */
    suspend fun lesson(id: String): StoredLesson? = withContext(dispatcher) {
        content.lessonById(id).executeAsOneOrNull()?.let {
            StoredLesson(
                id = it.id,
                topicId = it.topic_id,
                type = it.type,
                title = it.title,
                bodyMd = it.body_md,
                mediaUrl = it.media_url,
                videoStartS = it.video_start_s?.toInt(),
                videoEndS = it.video_end_s?.toInt(),
                sourceUrl = it.source_url,
                status = LessonStatus.fromWire(it.status),
                position = it.position.toInt(),
                createdAt = it.created_at,
                updatedAt = it.updated_at,
            )
        }
    }

    /** A lesson's title, or null. */
    suspend fun lessonTitle(id: String): String? = withContext(dispatcher) {
        content.lessonTitle(id).executeAsOneOrNull()
    }

    /** A value of the store's key/value settings (sync cursor and status, FR-19), or null. */
    suspend fun metaValue(key: String): String? = withContext(dispatcher) {
        meta.metaValue(key).executeAsOneOrNull()
    }

    suspend fun putMeta(key: String, value: String) {
        withContext(dispatcher) { meta.putMeta(key, value) }
    }

    suspend fun removeMeta(key: String) {
        withContext(dispatcher) { meta.deleteMeta(key) }
    }

    /**
     * Logs an emergency unlock from [start] to [end] (epoch ms, whole milliseconds) started
     * from [label] (FR-08). Returns the row's new version-4 UUID.
     */
    suspend fun recordEmergencyUnlock(start: Instant, end: Instant, label: String): String = withContext(dispatcher) {
        val id = randomUuidV4()
        unlocks.insertEmergencyUnlock(id, start.toEpochMilliseconds(), end.toEpochMilliseconds(), label)
        id
    }

    /** Every logged emergency unlock, oldest start first. */
    suspend fun emergencyUnlocks(): List<EmergencyUnlock> = withContext(dispatcher) {
        unlocks.emergencyUnlocks().executeAsList().map {
            EmergencyUnlock(
                id = it.id,
                startedAt = Instant.fromEpochMilliseconds(it.started_at),
                endsAt = Instant.fromEpochMilliseconds(it.ends_at),
                label = it.label,
            )
        }
    }

    suspend fun status(): StoredStatus = withContext(dispatcher) {
        StoredStatus(
            queued = reviews.countBySyncState(SyncState.QUEUED.wire).executeAsOne().toInt(),
            rejected = reviews.countBySyncState(SyncState.REJECTED.wire).executeAsOne().toInt(),
        )
    }

    // Call inside a transaction. Applies one review to [card] unless it is older than the
    // card's last review (history only, as on the backend); returns whether it applied.
    private fun applyReview(card: FsrsCard, cardId: String, rating: Int, at: Instant): Boolean {
        val last = card.lastReview
        if (last != null && at < last) return false
        writeFsrs(cardId, Fsrs.reviewCard(card, rating, at))
        return true
    }

    // Call inside a transaction, after the card's server state [start] was written.
    private fun replayQueued(cardId: String, start: FsrsCard) {
        var card = start
        for (r in reviews.queuedForCard(cardId).executeAsList()) {
            val at = Instant.fromEpochMilliseconds(r.reviewed_at)
            val last = card.lastReview
            val applied = last == null || at >= last
            if (applied) card = Fsrs.reviewCard(card, r.rating.toInt(), at)
            reviews.setApplied(applied = applied.toLong(), id = r.id)
        }
        if (card != start) writeFsrs(cardId, card)
    }

    private fun writeCard(c: StoredCard, replace: Boolean) {
        val f = c.fsrs
        val write = if (replace) content::upsertCard else content::insertCard
        write(
            c.id,
            c.lessonId,
            c.type,
            c.prompt,
            c.answer,
            c.explanation,
            c.optionsJson,
            f.stability,
            f.difficulty,
            f.due.toEpochMilliseconds(),
            f.state.wire,
            f.step?.toLong(),
            f.reps.toLong(),
            f.lapses.toLong(),
            f.lastReview?.toEpochMilliseconds(),
            c.createdAt,
            c.updatedAt,
        )
    }

    private fun writeFsrs(cardId: String, f: FsrsCard) {
        content.updateCardFsrs(
            stability = f.stability,
            difficulty = f.difficulty,
            due = f.due.toEpochMilliseconds(),
            state = f.state.wire,
            step = f.step?.toLong(),
            reps = f.reps.toLong(),
            lapses = f.lapses.toLong(),
            last_review = f.lastReview?.toEpochMilliseconds(),
            id = cardId,
        )
    }

    companion object {
        const val DEFAULT_MAX_REVIEWS = 20
        const val SESSION_MAX_REVIEWS_KEY = "session_max_reviews"

        /** Answers faster than this are stored with `too_fast`, as on the backend. */
        const val MIN_COUNTED_DURATION_MS = 3000L

        private val UUID_V4 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
    }
}

private fun Boolean.toLong(): Long = if (this) 1L else 0L

private fun Card.toFsrs() = FsrsCard(
    state = CardState.fromWire(state),
    step = step?.toInt(),
    stability = stability,
    difficulty = difficulty,
    due = Instant.fromEpochMilliseconds(due),
    lastReview = last_review?.let { Instant.fromEpochMilliseconds(it) },
    reps = reps.toInt(),
    lapses = lapses.toInt(),
)

private fun Card.toStored() = StoredCard(
    id = id,
    lessonId = lesson_id,
    type = type,
    prompt = prompt,
    answer = answer,
    explanation = explanation,
    optionsJson = options_json,
    fsrs = toFsrs(),
    createdAt = created_at,
    updatedAt = updated_at,
)

private fun Review.toStored() = StoredReview(
    id = id,
    cardId = card_id,
    rating = rating.toInt(),
    reviewedAt = Instant.fromEpochMilliseconds(reviewed_at),
    durationMs = duration_ms,
    answerMode = answer_mode,
    answerText = answer_text,
    applied = applied != 0L,
    tooFast = too_fast != 0L,
    createdAt = created_at,
    syncState = SyncState.fromWire(sync_state),
    localSeq = local_seq,
    rejectReason = reject_reason,
)
