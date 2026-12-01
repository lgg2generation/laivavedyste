package lt.ekdev.learnunlock.data.remote

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import lt.ekdev.learnunlock.data.local.StoredReview
import lt.ekdev.learnunlock.domain.fsrs.CardState
import lt.ekdev.learnunlock.domain.session.SyncState
import lt.ekdev.learnunlock.domain.settings.Credentials

/** FR-19: the backend HTTP client against Ktor's MockEngine. */
class LearnApiTest {

    private val creds = Credentials("http://minipc.tail1234.ts.net:8000", "tok_abcdefghijklmnopqrstuvwxyz0123456789ABCD")
    private val review = StoredReview(
        id = "0b6f4e8a-7c1d-4e2f-9a3b-5c6d7e8f9a0b",
        cardId = "c1",
        rating = 3,
        reviewedAt = Instant.parse("2026-12-01T06:00:00.123Z"),
        durationMs = 4200,
        answerMode = "typed",
        answerText = "Retrieval",
        applied = true,
        tooFast = false,
        createdAt = null,
        syncState = SyncState.QUEUED,
        localSeq = 1,
        rejectReason = null,
    )

    private val requests = mutableListOf<HttpRequestData>()

    private fun api(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
        LearnApi(MockEngine { request -> requests += request; handler(request) })

    private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))

    @Test
    fun fr19_postReviewSendsTheRecordedReview() = runTest {
        val api = api { json(TestJson.reviewResult(review.id, "c1"), HttpStatusCode.Created) }

        val outcome = api.postReview(creds, review)

        val ok = assertIs<ApiOutcome.Ok<PostedReview>>(outcome)
        assertEquals(201, ok.status)
        assertEquals(review.id, ok.value.review.id)
        assertEquals(CardState.REVIEW, ok.value.card.fsrs.state)
        assertEquals(9.99, ok.value.card.fsrs.stability)
        val r = requests.single()
        assertEquals(HttpMethod.Post, r.method)
        assertEquals("/reviews", r.url.encodedPath)
        assertEquals("minipc.tail1234.ts.net", r.url.host)
        assertEquals(8000, r.url.port)
        assertEquals("Bearer ${creds.token}", r.headers[HttpHeaders.Authorization])
        val body = LearnJson.parseToJsonElement(r.body.toByteArray().decodeToString()).jsonObject
        assertEquals(review.id, body["id"]!!.jsonPrimitive.content)
        assertEquals("c1", body["card_id"]!!.jsonPrimitive.content)
        assertEquals(3, body["rating"]!!.jsonPrimitive.int)
        assertEquals("2026-12-01T06:00:00.123Z", body["reviewed_at"]!!.jsonPrimitive.content)
        assertEquals(4200, body["duration_ms"]!!.jsonPrimitive.long)
        assertEquals("typed", body["answer_mode"]!!.jsonPrimitive.content)
    }

    @Test
    fun fr19_nullAnswerFieldsAreLeftOut() = runTest {
        val api = api { json(TestJson.reviewResult(review.id, "c1"), HttpStatusCode.Created) }

        api.postReview(creds, review.copy(answerMode = null, answerText = null))

        val body = LearnJson.parseToJsonElement(requests.single().body.toByteArray().decodeToString()) as JsonObject
        assertEquals(setOf("id", "card_id", "rating", "reviewed_at", "duration_ms"), body.keys)
    }

    @Test
    fun fr19_sessionRequestCarriesTheTimeZone() = runTest {
        val api = api { json("""{"date":"2026-12-01","reviews_due_total":12,"reviews_done_today":3,"max_reviews":5,"reviews":[]}""") }

        val outcome = api.sessionToday(creds, "Europe/Vilnius")

        assertEquals(ServerSession(reviewsDueTotal = 12, reviewsDoneToday = 3, maxReviews = 5), assertIs<ApiOutcome.Ok<ServerSession>>(outcome).value)
        val r = requests.single()
        assertEquals(HttpMethod.Get, r.method)
        assertEquals("/session/today", r.url.encodedPath)
        assertEquals("Europe/Vilnius", r.url.parameters["tz"])
        assertEquals("Bearer ${creds.token}", r.headers[HttpHeaders.Authorization])
    }

    @Test
    fun fr19_reviewPageRequestCarriesLimitAndSince() = runTest {
        val api = api { json("[" + TestJson.reviewOut("r1", "c1", "2026-12-01T06:00:01.234567Z") + "]") }
        val since = Instant.parse("2026-12-01T05:55:00Z")

        val first = api.reviews(creds, since = null, limit = 2)
        val second = api.reviews(creds, since = since, limit = 2)

        assertEquals(listOf("r1"), assertIs<ApiOutcome.Ok<List<lt.ekdev.learnunlock.data.local.ServerReview>>>(first).value.map { it.id })
        assertIs<ApiOutcome.Ok<*>>(second)
        assertEquals("/reviews", requests[0].url.encodedPath)
        assertEquals("2", requests[0].url.parameters["limit"])
        assertNull(requests[0].url.parameters["since"])
        assertEquals("2", requests[1].url.parameters["limit"])
        assertEquals(since, Instant.parse(requests[1].url.parameters["since"]!!))
    }

    @Test
    fun fr19_unknownResponseFieldsAreIgnored() = runTest {
        val card = TestJson.card("c1").dropLast(1) + ""","future_field":1}"""
        val api = api { json("[$card]") }

        val outcome = api.cards(creds)

        assertEquals(listOf("c1"), assertIs<ApiOutcome.Ok<List<lt.ekdev.learnunlock.data.local.StoredCard>>>(outcome).value.map { it.id })
    }

    @Test
    fun fr19_statusMapsToOutcome() = runTest {
        val cases: List<Pair<HttpStatusCode, String>> = listOf(
            HttpStatusCode.OK to "ok200",
            HttpStatusCode.Created to "ok201",
            HttpStatusCode.Conflict to "rejected",
            HttpStatusCode.UnprocessableEntity to "rejected",
            HttpStatusCode.NotFound to "rejected",
            HttpStatusCode.Unauthorized to "unauthorized",
            HttpStatusCode.RequestTimeout to "offline",
            HttpStatusCode.TooManyRequests to "server",
            HttpStatusCode.InternalServerError to "server",
            HttpStatusCode.BadGateway to "server",
        )
        for ((status, expected) in cases) {
            val api = api {
                when (status) {
                    HttpStatusCode.Conflict -> json("""{"detail":{"code":"id_conflict"}}""", status)
                    HttpStatusCode.UnprocessableEntity ->
                        json("""{"detail":[{"type":"value_error","loc":["body","rating"],"msg":"x"}]}""", status)
                    else -> json(TestJson.reviewResult(review.id, "c1"), status)
                }
            }
            val outcome = api.postReview(creds, review)
            val actual = when (outcome) {
                is ApiOutcome.Ok -> "ok${outcome.status}"
                is ApiOutcome.Rejected -> "rejected"
                ApiOutcome.Unauthorized -> "unauthorized"
                ApiOutcome.Offline -> "offline"
                ApiOutcome.ServerError -> "server"
                ApiOutcome.BadResponse -> "bad"
            }
            assertEquals(expected, actual, "status ${status.value}")
            if (status == HttpStatusCode.Conflict) assertEquals("409 id_conflict", (outcome as ApiOutcome.Rejected).reason)
            if (status == HttpStatusCode.UnprocessableEntity) assertEquals("422 rating", (outcome as ApiOutcome.Rejected).reason)
            if (status == HttpStatusCode.NotFound) assertEquals(ApiOutcome.Rejected(404, "404"), outcome)
        }
    }

    @Test
    fun fr19_networkErrorIsOffline() = runTest {
        val api = api { throw RuntimeException("connection refused to ${it.url}") }

        assertEquals(ApiOutcome.Offline, api.postReview(creds, review))
        assertEquals(ApiOutcome.Offline, api.topics(creds))
    }

    @Test
    fun fr19_redirectsAreNotFollowed() = runTest {
        val api = api {
            respond("", HttpStatusCode.TemporaryRedirect, headersOf(HttpHeaders.Location, "http://evil.example.org/reviews"))
        }

        assertEquals(ApiOutcome.BadResponse, api.postReview(creds, review))
        assertEquals(1, requests.size)
    }

    @Test
    fun fr19_unreadableBodyIsABadResponse() = runTest {
        val api = api { json("""[{"id":"c1"}]""") }

        assertEquals(ApiOutcome.BadResponse, api.cards(creds))
    }

    @Test
    fun fr19_rejectReasonKeepsOnlyShortCodes() {
        assertEquals("id_conflict", LearnApi.errorCode("""{"detail":{"code":"id_conflict"}}"""))
        assertEquals("since", LearnApi.errorCode("""{"detail":[{"loc":["query","since"]}]}"""))
        assertNull(LearnApi.errorCode("""{"detail":{"code":"Bearer tok_ABC"}}"""))
        assertNull(LearnApi.errorCode("""{"detail":"card not found"}"""))
    }

    // FR-12: the share outbox's call.

    @Test
    fun fr12_postIngestSendsUrlAndNote() = runTest {
        val api = api { json(TestJson.ingestResult(created = true), HttpStatusCode.Created) }

        val outcome = api.postIngest(creds, "https://www.anthropic.com/news/mcp", "MCP spec change")

        val ok = assertIs<ApiOutcome.Ok<Boolean?>>(outcome)
        assertEquals(true, ok.value)
        assertEquals(201, ok.status)
        val r = requests.single()
        assertEquals(HttpMethod.Post, r.method)
        assertEquals("http://minipc.tail1234.ts.net:8000/ingest", r.url.toString())
        assertEquals("Bearer ${creds.token}", r.headers[HttpHeaders.Authorization])
        assertEquals(
            """{"url":"https://www.anthropic.com/news/mcp","note":"MCP spec change"}""",
            r.body.toByteArray().decodeToString(),
        )
    }

    @Test
    fun fr12_postIngestWithoutNoteAndAKnownLink() = runTest {
        val api = api { json(TestJson.ingestResult(created = false), HttpStatusCode.OK) }

        val outcome = api.postIngest(creds, "https://example.org/a", null)

        val ok = assertIs<ApiOutcome.Ok<Boolean?>>(outcome)
        assertEquals(false, ok.value)
        assertEquals(200, ok.status)
        assertEquals("""{"url":"https://example.org/a"}""", requests.single().body.toByteArray().decodeToString())
    }

    @Test
    fun fr12_postIngestUnreadable2xxIsStillOk() = runTest {
        val api = api { json("not json", HttpStatusCode.Created) }

        val ok = assertIs<ApiOutcome.Ok<Boolean?>>(api.postIngest(creds, "https://example.org/a", null))
        assertNull(ok.value)
        assertEquals(201, ok.status)
    }

    @Test
    fun fr12_postIngestRefusalAndBadToken() = runTest {
        val refused = api { json("""{"detail":[{"loc":["body","url"],"msg":"bad"}]}""", HttpStatusCode.UnprocessableEntity) }
        assertIs<ApiOutcome.Rejected>(refused.postIngest(creds, "https://example.org/a", null))
        val denied = api { json("""{"detail":"no"}""", HttpStatusCode.Unauthorized) }
        assertEquals(ApiOutcome.Unauthorized, denied.postIngest(creds, "https://example.org/a", null))
    }
}

/** JSON bodies the backend would send, for LearnApi and SyncEngine tests. */
internal object TestJson {

    fun card(
        id: String,
        lessonId: String = "l",
        stability: Double = 9.99,
        due: String = "2026-12-05T06:00:00Z",
        state: String = "review",
        lastReview: String? = "2026-12-01T06:00:00.123Z",
    ): String = """{"id":"$id","lesson_id":"$lessonId","type":"recall","prompt":"P $id","answer":"A",""" +
        """"explanation":null,"options":null,"stability":$stability,"difficulty":5.0,"due":"$due",""" +
        """"state":"$state","step":null,"reps":1,"lapses":0,""" +
        """"last_review":${lastReview?.let { "\"$it\"" } ?: "null"},""" +
        """"created_at":"2026-11-01T10:00:00Z","updated_at":"2026-11-01T10:00:00Z"}"""

    fun reviewOut(
        id: String,
        cardId: String,
        createdAt: String = "2026-12-01T06:00:01.234567Z",
        rating: Int = 3,
        reviewedAt: String = "2026-12-01T06:00:00.123Z",
    ): String = """{"id":"$id","card_id":"$cardId","rating":$rating,"reviewed_at":"$reviewedAt",""" +
        """"duration_ms":4200,"answer_mode":"typed","answer_text":"Retrieval","too_fast":false,""" +
        """"applied":true,"created_at":"$createdAt"}"""

    fun reviewResult(
        reviewId: String,
        cardId: String,
        stability: Double = 9.99,
        due: String = "2026-12-05T06:00:00Z",
        reviewedAt: String = "2026-12-01T06:00:00.123Z",
    ): String = """{"review":${reviewOut(reviewId, cardId, reviewedAt = reviewedAt)},""" +
        """"card":${card(cardId, stability = stability, due = due, lastReview = reviewedAt)}}"""

    fun topic(id: String, name: String = "Topic $id"): String =
        """{"id":"$id","slug":"slug-$id","name":"$name","kind":"phase","position":0,""" +
            """"created_at":"2026-11-01T10:00:00Z","updated_at":"2026-11-01T10:00:00Z"}"""

    fun lesson(id: String, topicId: String = "t", status: String = "active"): String =
        """{"id":"$id","topic_id":"$topicId","type":"text","title":"Lesson $id","body_md":"Body",""" +
            """"media_url":null,"video_start_s":null,"video_end_s":null,"source_url":null,""" +
            """"status":"$status","position":0,"created_at":"2026-11-01T10:00:00Z","updated_at":"2026-11-01T10:00:00Z"}"""

    fun session(dueTotal: Int = 0, doneToday: Int = 0, maxReviews: Int = 20): String =
        """{"date":"2026-12-01","tz":"UTC","reviews_due_total":$dueTotal,"reviews_done_today":$doneToday,""" +
            """"max_reviews":$maxReviews,"reviews":[],"new_lesson":null}"""

    fun ingestResult(created: Boolean): String =
        """{"created":$created,"item":{"id":"6f1c2d3e-4b5a-4c6d-8e7f-9a0b1c2d3e4f","origin":"webhook",""" +
            """"url":"https://example.org/a","canonical_url":"https://example.org/a","note":null,"title":null,""" +
            """"status":"new","relevance":null,"reason":null,"topic_slug":null,"lesson_id":null,"attempts":0,""" +
            """"last_error":null,"created_at":"2026-12-01T07:00:00Z","updated_at":"2026-12-01T07:00:00Z"}}"""
}
