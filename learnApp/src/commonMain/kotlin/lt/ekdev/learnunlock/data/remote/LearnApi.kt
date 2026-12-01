package lt.ekdev.learnunlock.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import lt.ekdev.learnunlock.data.local.ServerReview
import lt.ekdev.learnunlock.data.local.StoredCard
import lt.ekdev.learnunlock.data.local.StoredLesson
import lt.ekdev.learnunlock.data.local.StoredReview
import lt.ekdev.learnunlock.data.local.StoredTopic
import lt.ekdev.learnunlock.domain.inbox.InboxEntry
import lt.ekdev.learnunlock.domain.settings.Credentials

/**
 * What one backend call came to (FR-19, `add-app-sync` design §3). Carries no exception
 * text and no response body beyond a short, sanitised error code, so nothing here can
 * hold the token or the URL.
 */
sealed interface ApiOutcome<out T> {
    /** 2xx, body read and converted. [status] tells a new review (201) from a replay (200). */
    data class Ok<out T>(val value: T, val status: Int) : ApiOutcome<T>

    /** 409, 422 or another 4xx except 401/408/429. [reason] is `"<status> <code or field>"`. */
    data class Rejected(val status: Int, val reason: String) : ApiOutcome<Nothing>

    /** 401: the token was not accepted. */
    data object Unauthorized : ApiOutcome<Nothing>

    /** No answer: network error, timeout or 408. */
    data object Offline : ApiOutcome<Nothing>

    /** 429 or 5xx. */
    data object ServerError : ApiOutcome<Nothing>

    /** A 2xx whose body the app cannot read, or a redirect (never followed). */
    data object BadResponse : ApiOutcome<Nothing>
}

/**
 * The backend's HTTP API over Ktor (FR-19). Every call takes the [Credentials] to use:
 * the base URL and `Authorization: Bearer <token>`, set per request. No Ktor `Logging`
 * plugin is installed, so neither the token nor bodies are ever logged.
 */
class LearnApi(engine: HttpClientEngine) {

    private val client = HttpClient(engine) {
        expectSuccess = false
        // A redirect could carry the bearer token to another host: never follow one (3xx → BadResponse).
        followRedirects = false
        install(ContentNegotiation) { json(LearnJson) }
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
        }
    }

    suspend fun postReview(creds: Credentials, review: StoredReview): ApiOutcome<PostedReview> =
        call(
            send = {
                client.post("${creds.url}/reviews") {
                    auth(creds)
                    contentType(ContentType.Application.Json)
                    setBody(review.toCreateDto())
                }
            },
            read = { r -> r.body<ReviewResultDto>().let { PostedReview(it.review.toServerReview(), it.card.toStoredCard()) } },
        )

    suspend fun topics(creds: Credentials): ApiOutcome<List<StoredTopic>> = call(
        send = { client.get("${creds.url}/topics") { auth(creds) } },
        read = { r -> r.body<List<TopicOutDto>>().map { it.toStoredTopic() } },
    )

    suspend fun lessons(creds: Credentials): ApiOutcome<List<StoredLesson>> = call(
        send = { client.get("${creds.url}/lessons") { auth(creds) } },
        read = { r -> r.body<List<LessonOutDto>>().map { it.toStoredLesson() } },
    )

    suspend fun cards(creds: Credentials): ApiOutcome<List<StoredCard>> = call(
        send = { client.get("${creds.url}/cards") { auth(creds) } },
        read = { r -> r.body<List<CardOutDto>>().map { it.toStoredCard() } },
    )

    /** One page of `GET /reviews`: rows created at or after [since] (all without it), at most [limit]. */
    suspend fun reviews(creds: Credentials, since: Instant?, limit: Int): ApiOutcome<List<ServerReview>> = call(
        send = {
            client.get("${creds.url}/reviews") {
                auth(creds)
                url.parameters.append("limit", limit.toString())
                if (since != null) url.parameters.append("since", since.toString())
            }
        },
        read = { r -> r.body<List<ReviewOutDto>>().map { it.toServerReview() } },
    )

    /** `GET /session/today?tz=<zoneId>`. */
    suspend fun sessionToday(creds: Credentials, zoneId: String): ApiOutcome<ServerSession> = call(
        send = {
            client.get("${creds.url}/session/today") {
                auth(creds)
                url.parameters.append("tz", zoneId)
            }
        },
        read = { r -> r.body<SessionOutDto>().toServerSession() },
    )

    /** `POST /grades` (FR-24): asks the backend to grade an explain-back answer; 202 new, 200 replay. */
    suspend fun postGrade(creds: Credentials, request: GradeRequestDto): ApiOutcome<GradeDto> = call(
        send = {
            client.post("${creds.url}/grades") {
                auth(creds)
                contentType(ContentType.Application.Json)
                setBody(request)
            }
        },
        read = { r -> r.body<GradeDto>() },
    )

    /** `GET /grades/{review_id}` (FR-24). */
    suspend fun getGrade(creds: Credentials, reviewId: String): ApiOutcome<GradeDto> = call(
        send = { client.get("${creds.url}/grades/$reviewId") { auth(creds) } },
        read = { r -> r.body<GradeDto>() },
    )

    /** `GET /inbox` (FR-22): drafts in the server's order; one unreadable entry makes it [ApiOutcome.BadResponse]. */
    suspend fun inbox(creds: Credentials): ApiOutcome<List<InboxEntry>> = call(
        send = { client.get("${creds.url}/inbox") { auth(creds) } },
        read = { r -> r.body<List<InboxEntryDto>>().toInboxEntries() },
    )

    /** `POST /inbox/{id}/approve`, no body (FR-22). A non-UUID [id] is [ApiOutcome.BadResponse] without a request. */
    suspend fun approveInbox(creds: Credentials, id: String): ApiOutcome<Unit> = inboxAction(creds, id, "approve")

    /** `POST /inbox/{id}/archive`, no body (FR-22). A non-UUID [id] is [ApiOutcome.BadResponse] without a request. */
    suspend fun archiveInbox(creds: Credentials, id: String): ApiOutcome<Unit> = inboxAction(creds, id, "archive")

    private suspend fun inboxAction(creds: Credentials, id: String, verb: String): ApiOutcome<Unit> {
        if (!isCanonicalUuid(id)) return ApiOutcome.BadResponse
        // The answer's lesson is not read: the sync that follows pulls it.
        return call(
            send = { client.post("${creds.url}/inbox/$id/$verb") { auth(creds) } },
            read = { },
        )
    }

    /**
     * `POST /ingest` (FR-12, FR-14): queue a shared link for the news pipeline. The body holds
     * only `url` and, when not null, `note`. Ok's value is the backend's `created` (false: it
     * already had that link), or null for a 2xx whose body the app cannot read (the backend
     * took the request, so the outbox must not keep resending it).
     */
    suspend fun postIngest(creds: Credentials, url: String, note: String?): ApiOutcome<Boolean?> = call(
        send = {
            client.post("${creds.url}/ingest") {
                auth(creds)
                contentType(ContentType.Application.Json)
                setBody(IngestCreateDto(url = url, note = note))
            }
        },
        read = { r ->
            try {
                r.body<IngestResultDto>().created
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        },
    )

    private fun HttpRequestBuilder.auth(creds: Credentials) {
        header(HttpHeaders.Authorization, "Bearer ${creds.token}")
    }

    private suspend fun <T> call(
        send: suspend () -> HttpResponse,
        read: suspend (HttpResponse) -> T,
    ): ApiOutcome<T> {
        val response = try {
            send()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive() // a real cancellation propagates
            return ApiOutcome.Offline // a timeout surfaced as a cancellation
        } catch (e: Exception) {
            return ApiOutcome.Offline // exception text may hold the URL: never kept
        }
        val status = response.status.value
        return when {
            status in 200..299 -> try {
                ApiOutcome.Ok(read(response), status)
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                ApiOutcome.Offline
            } catch (e: Exception) {
                ApiOutcome.BadResponse
            }
            status == 401 -> ApiOutcome.Unauthorized
            status == 408 -> ApiOutcome.Offline
            status == 429 || status >= 500 -> ApiOutcome.ServerError
            status in 400..499 -> ApiOutcome.Rejected(status, rejectReason(status, response))
            else -> ApiOutcome.BadResponse // 1xx/3xx: redirects are not followed
        }
    }

    private suspend fun rejectReason(status: Int, response: HttpResponse): String {
        val code = try {
            errorCode(response.bodyAsText())
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (e: Exception) {
            null
        }
        return if (code == null) "$status" else "$status $code"
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val REQUEST_TIMEOUT_MS = 30_000L

        private val SAFE_CODE = Regex("^[a-z0-9_]{1,40}$")

        /**
         * `detail.code` (`{"detail": {"code": "id_conflict"}}`) or the field of the first
         * validation error (`{"detail": [{"loc": ["body", "rating"], …}]}`); only short
         * lowercase codes are kept, so a body can never smuggle other text into a stored reason.
         */
        internal fun errorCode(body: String): String? {
            val detail = (LearnJson.parseToJsonElement(body) as? JsonObject)?.get("detail") ?: return null
            val raw = when (detail) {
                is JsonObject -> (detail["code"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                is JsonArray -> ((detail.firstOrNull() as? JsonObject)?.get("loc") as? JsonArray)
                    ?.lastOrNull()?.let { it as? JsonPrimitive }?.takeIf { it.isString }?.content
                else -> null
            }
            return raw?.takeIf { SAFE_CODE.matches(it) }
        }
    }
}
