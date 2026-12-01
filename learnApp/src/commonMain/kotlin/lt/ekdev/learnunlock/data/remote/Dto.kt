package lt.ekdev.learnunlock.data.remote

import kotlinx.datetime.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import lt.ekdev.learnunlock.data.local.ServerReview
import lt.ekdev.learnunlock.data.local.StoredCard
import lt.ekdev.learnunlock.data.local.StoredLesson
import lt.ekdev.learnunlock.data.local.StoredReview
import lt.ekdev.learnunlock.data.local.StoredTopic
import lt.ekdev.learnunlock.domain.fsrs.CardState
import lt.ekdev.learnunlock.domain.fsrs.FsrsCard
import lt.ekdev.learnunlock.domain.session.LessonStatus

// Wire shapes of the backend's JSON (FR-19). Only the fields the app uses are declared;
// unknown fields are ignored (see [LearnJson]), so backend additions don't break the phone.

/** JSON settings for the backend: unknown keys ignored, nulls left out of request bodies. */
val LearnJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

@Serializable
data class ReviewCreateDto(
    val id: String,
    @SerialName("card_id") val cardId: String,
    val rating: Int,
    @SerialName("reviewed_at") val reviewedAt: String,
    @SerialName("duration_ms") val durationMs: Long,
    @SerialName("answer_mode") val answerMode: String? = null,
    @SerialName("answer_text") val answerText: String? = null,
)

@Serializable
data class ReviewOutDto(
    val id: String,
    @SerialName("card_id") val cardId: String,
    val rating: Int,
    @SerialName("reviewed_at") val reviewedAt: String,
    @SerialName("duration_ms") val durationMs: Long,
    @SerialName("answer_mode") val answerMode: String? = null,
    @SerialName("answer_text") val answerText: String? = null,
    @SerialName("too_fast") val tooFast: Boolean,
    val applied: Boolean,
    @SerialName("created_at") val createdAt: String,
)

@Serializable
data class CardOutDto(
    val id: String,
    @SerialName("lesson_id") val lessonId: String,
    val type: String,
    val prompt: String,
    val answer: String? = null,
    val explanation: String? = null,
    val options: List<String>? = null,
    val stability: Double? = null,
    val difficulty: Double? = null,
    val due: String,
    val state: String,
    val step: Int? = null,
    val reps: Int,
    val lapses: Int,
    @SerialName("last_review") val lastReview: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

@Serializable
data class ReviewResultDto(val review: ReviewOutDto, val card: CardOutDto)

@Serializable
data class TopicOutDto(
    val id: String,
    val slug: String,
    val name: String,
    val kind: String,
    val position: Int,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

@Serializable
data class LessonOutDto(
    val id: String,
    @SerialName("topic_id") val topicId: String,
    val type: String,
    val title: String,
    @SerialName("body_md") val bodyMd: String? = null,
    @SerialName("media_url") val mediaUrl: String? = null,
    @SerialName("video_start_s") val videoStartS: Int? = null,
    @SerialName("video_end_s") val videoEndS: Int? = null,
    @SerialName("source_url") val sourceUrl: String? = null,
    val status: String,
    val position: Int,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
)

/** The parts of `GET /session/today` the phone keeps: the limit and the server's counts. */
@Serializable
data class SessionOutDto(
    @SerialName("reviews_due_total") val reviewsDueTotal: Int,
    @SerialName("reviews_done_today") val reviewsDoneToday: Int,
    @SerialName("max_reviews") val maxReviews: Int,
)

/** `POST /ingest` body (FR-12): the backend forbids unknown fields, so nothing else. */
@Serializable
data class IngestCreateDto(val url: String, val note: String? = null)

/** The part of the `POST /ingest` answer the phone reads. */
@Serializable
data class IngestResultDto(val created: Boolean)

/** A `POST /reviews` answer in the store's types. */
data class PostedReview(val review: ServerReview, val card: StoredCard)

/** What `GET /session/today` told the phone. */
data class ServerSession(val reviewsDueTotal: Int, val reviewsDoneToday: Int, val maxReviews: Int)

private val optionsSerializer = ListSerializer(String.serializer())

// Conversions throw IllegalArgumentException on a value the app cannot read (an unknown
// state, an unparseable time); LearnApi turns that into ApiOutcome.BadResponse.

fun StoredReview.toCreateDto() = ReviewCreateDto(
    id = id,
    cardId = cardId,
    rating = rating,
    reviewedAt = reviewedAt.toString(),
    durationMs = durationMs,
    answerMode = answerMode,
    answerText = answerText,
)

fun ReviewOutDto.toServerReview() = ServerReview(
    id = id,
    cardId = cardId,
    rating = rating,
    reviewedAt = Instant.parse(reviewedAt),
    durationMs = durationMs,
    answerMode = answerMode,
    answerText = answerText,
    applied = applied,
    tooFast = tooFast,
    createdAt = createdAt,
)

fun CardOutDto.toStoredCard() = StoredCard(
    id = id,
    lessonId = lessonId,
    type = type,
    prompt = prompt,
    answer = answer,
    explanation = explanation,
    optionsJson = options?.let { LearnJson.encodeToString(optionsSerializer, it) },
    fsrs = FsrsCard(
        state = CardState.fromWire(state),
        step = step,
        stability = stability,
        difficulty = difficulty,
        due = Instant.parse(due),
        lastReview = lastReview?.let { Instant.parse(it) },
        reps = reps,
        lapses = lapses,
    ),
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun TopicOutDto.toStoredTopic() = StoredTopic(id, slug, name, kind, position, createdAt, updatedAt)

fun LessonOutDto.toStoredLesson() = StoredLesson(
    id = id,
    topicId = topicId,
    type = type,
    title = title,
    bodyMd = bodyMd,
    mediaUrl = mediaUrl,
    videoStartS = videoStartS,
    videoEndS = videoEndS,
    sourceUrl = sourceUrl,
    status = LessonStatus.fromWire(status),
    position = position,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun SessionOutDto.toServerSession() = ServerSession(reviewsDueTotal, reviewsDoneToday, maxReviews)

/** `POST /grades` body (FR-24): exactly these four fields. */
@Serializable
data class GradeRequestDto(
    @SerialName("review_id") val reviewId: String,
    @SerialName("card_id") val cardId: String,
    @SerialName("answer_text") val answerText: String,
    @SerialName("answer_mode") val answerMode: String,
)

/** `POST /grades` and `GET /grades/{review_id}` answer (FR-24); `status` is pending, grading, done or failed. */
@Serializable
data class GradeDto(
    @SerialName("review_id") val reviewId: String,
    @SerialName("card_id") val cardId: String,
    val status: String,
    val score: Int? = null,
    @SerialName("suggested_rating") val suggestedRating: Int? = null,
    @SerialName("missing_points") val missingPoints: List<String>? = null,
    val feedback: String? = null,
    val error: String? = null,
)
