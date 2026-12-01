package lt.ekdev.learnunlock.domain.session

import kotlinx.datetime.Instant
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The day's work, fixed when the session is first opened on a local date and stored in
 * the local store's meta table under [META_KEY] (FR-18, `add-session-screen` design §2).
 * Later builds the same day only add ids; [completedAtMs] is set once, when a non-empty
 * plan is first found complete, and from then on the plan is neither extended nor
 * un-completed (§3).
 */
@Serializable
data class SessionPlan(
    /** Local date (ISO `yyyy-mm-dd`) in the device time zone. */
    val date: String,
    val startedAtMs: Long,
    /** `Session.reviews` order (due, then id). */
    val reviewCardIds: List<String>,
    val lessonId: String?,
    val lessonCardIds: List<String>,
    val lessonReadAtMs: Long? = null,
    val completedAtMs: Long? = null,
) {
    /** The plan's review card ids, then its lesson card ids, each once. */
    val cardIds: List<String> get() = (reviewCardIds + lessonCardIds).distinct()

    /** No card and no lesson: "Nothing to learn today"; never stamped complete. */
    val isEmpty: Boolean get() = reviewCardIds.isEmpty() && lessonCardIds.isEmpty() && lessonId == null

    /**
     * This plan plus what a fresh [session] of the same day adds: its review ids the plan
     * does not hold; its lesson when the plan has none; its lesson's missing card ids when
     * it is the plan's lesson; nothing of another lesson. Never removes an id. A completed
     * plan is returned unchanged.
     */
    fun extendedWith(session: Session): SessionPlan {
        if (completedAtMs != null) return this
        val held = HashSet<String>().apply {
            addAll(reviewCardIds)
            addAll(lessonCardIds)
        }
        val reviews = reviewCardIds + session.reviews.filter { held.add(it) }
        val fresh = session.newLesson
        return when {
            fresh == null -> copy(reviewCardIds = reviews)
            lessonId == null -> copy(
                reviewCardIds = reviews,
                lessonId = fresh.lessonId,
                lessonCardIds = lessonCardIds + fresh.cardIds.filter { held.add(it) },
            )
            fresh.lessonId == lessonId -> copy(
                reviewCardIds = reviews,
                lessonCardIds = lessonCardIds + fresh.cardIds.filter { held.add(it) },
            )
            else -> copy(reviewCardIds = reviews)
        }
    }

    fun encode(): String = PlanJson.encodeToString(serializer(), this)

    companion object {
        const val META_KEY = "session_plan"

        fun from(session: Session, now: Instant): SessionPlan = SessionPlan(
            date = session.date.toString(),
            startedAtMs = now.toEpochMilliseconds(),
            reviewCardIds = session.reviews,
            lessonId = session.newLesson?.lessonId,
            lessonCardIds = session.newLesson?.cardIds.orEmpty(),
        )

        /** The stored plan, or null when [text] is missing or cannot be decoded. */
        fun decode(text: String?): SessionPlan? {
            if (text == null) return null
            return try {
                PlanJson.decodeFromString(serializer(), text)
            } catch (e: SerializationException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }
}

private val PlanJson = Json { ignoreUnknownKeys = true }
