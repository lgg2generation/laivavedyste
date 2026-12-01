package lt.ekdev.learnunlock.grading

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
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
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.remote.LearnJson
import lt.ekdev.learnunlock.domain.settings.Credentials
import lt.ekdev.learnunlock.sync.FakeCredentialStore

/** FR-15: the grade client against Ktor's MockEngine, on `runTest` virtual time. */
class ApiExplainGraderTest {

    private val creds = Credentials("http://pc.tail1234.ts.net:8000", "T")
    private val r = "3f2b8c1e-4d5a-4b6c-8d7e-9f0a1b2c3d4e"
    private val e1 = "00000000-0000-4000-8000-0000000000e1"

    private class Sent(val request: HttpRequestData, val atMs: Long, val body: String)

    private val sent = mutableListOf<Sent>()

    // The engine runs on the test scheduler, so every request and delay is on virtual time.
    private fun TestScope.grader(
        stored: Credentials? = creds,
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): ApiExplainGrader {
        val config = MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { request ->
                sent += Sent(request, testScheduler.currentTime, request.body.toByteArray().decodeToString())
                handler(request)
            }
        }
        return ApiExplainGrader(LearnApi(MockEngine(config)), FakeCredentialStore(stored))
    }

    private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))

    private fun grade(status: String, score: Int? = null, suggested: Int? = null, points: String = "null", feedback: String? = null) =
        """{"review_id":"$r","card_id":"$e1","status":"$status","score":${score ?: "null"},""" +
            """"suggested_rating":${suggested ?: "null"},"missing_points":$points,""" +
            """"feedback":${feedback?.let { "\"$it\"" } ?: "null"},"error":null}"""

    @Test
    fun fr15_theGradeClientAsksAndPolls() = runTest {
        var gets = 0
        val grader = grader { request ->
            if (request.method == HttpMethod.Post) {
                json(grade("pending"), HttpStatusCode.Accepted)
            } else {
                gets++
                when (gets) {
                    1 -> json(grade("pending"))
                    2 -> json(grade("grading"))
                    else -> json(grade("done", 1, 2, """["generation"]""", "Half there."))
                }
            }
        }

        val outcome = grader.grade(r, e1, "Retrieval", "spoken")

        assertEquals(GradeOutcome.Graded(Grade(1, 2, listOf("generation"), "Half there.")), outcome)
        assertEquals(4, sent.size)
        val post = sent[0]
        assertEquals(HttpMethod.Post, post.request.method)
        assertEquals("http://pc.tail1234.ts.net:8000/grades", post.request.url.toString())
        assertEquals("Bearer T", post.request.headers[HttpHeaders.Authorization])
        assertEquals(0L, post.atMs)
        val body = LearnJson.parseToJsonElement(post.body).jsonObject
        assertEquals(setOf("review_id", "card_id", "answer_text", "answer_mode"), body.keys)
        assertEquals(r, body["review_id"]!!.jsonPrimitive.content)
        assertEquals(e1, body["card_id"]!!.jsonPrimitive.content)
        assertEquals("Retrieval", body["answer_text"]!!.jsonPrimitive.content)
        assertEquals("spoken", body["answer_mode"]!!.jsonPrimitive.content)
        val polls = sent.drop(1)
        assertTrue(polls.all { it.request.method == HttpMethod.Get })
        assertTrue(polls.all { it.request.url.toString() == "http://pc.tail1234.ts.net:8000/grades/$r" })
        assertTrue(polls.all { it.request.headers[HttpHeaders.Authorization] == "Bearer T" })
        assertEquals(listOf(1_000L, 2_000L, 3_000L), polls.map { it.atMs })
    }

    @Test
    fun fr15_theGradeClientGivesUpAtTheTimeLimit() = runTest {
        val grader = grader { request ->
            if (request.method == HttpMethod.Post) json(grade("pending"), HttpStatusCode.Accepted) else json(grade("pending"))
        }

        val outcome = grader.grade(r, e1, "Retrieval", "typed")

        assertEquals(GradeOutcome.Unavailable, outcome)
        assertEquals(30_000L, currentTime)
        val countAtLimit = sent.size
        assertTrue(sent.all { it.atMs < 30_000L })
        testScheduler.advanceTimeBy(10_000)
        testScheduler.runCurrent()
        assertEquals(countAtLimit, sent.size, "no request after the limit")
    }

    @Test
    fun fr15_aFailedPostIsNotSentAgain() = runTest {
        for (status in listOf(422, 409, 429, 401, 500)) {
            sent.clear()
            val grader = grader { json("""{"detail":{"code":"x"}}""", HttpStatusCode.fromValue(status)) }

            assertEquals(GradeOutcome.Unavailable, grader.grade(r, e1, "Retrieval", "typed"), "status $status")
            assertEquals(1, sent.size, "status $status")
        }
        sent.clear()
        val offline = grader { throw IllegalStateException("network down http://pc.tail1234.ts.net T") }
        assertEquals(GradeOutcome.Unavailable, offline.grade(r, e1, "Retrieval", "typed"))
        assertEquals(1, sent.size)
    }

    @Test
    fun fr15_badGradesAreUnavailable() = runTest {
        val bodies = listOf(
            grade("done", 3, 5, """["x"]""", "Wrong rating."),
            """{"review_id":"$r","card_id":"$e1","status":"failed","score":null,"suggested_rating":null,"missing_points":null,"feedback":null,"error":"budget"}""",
        )
        for (b in bodies) {
            val grader = grader { request ->
                if (request.method == HttpMethod.Post) json(grade("pending"), HttpStatusCode.Accepted) else json(b)
            }
            assertEquals(GradeOutcome.Unavailable, grader.grade(r, e1, "Retrieval", "typed"), b)
        }
        val unreadable = grader { json("not json") }
        assertEquals(GradeOutcome.Unavailable, unreadable.grade(r, e1, "Retrieval", "typed"))
    }

    @Test
    fun fr15_noCredentialsMakesNoRequest() = runTest {
        val grader = grader(stored = null) { json(grade("done", 3, 4, "[]", "Great.")) }

        assertEquals(GradeOutcome.Unavailable, grader.grade(r, e1, "Retrieval", "typed"))
        assertEquals(0, sent.size)
    }

    @Test
    fun fr15_longTextIsCutAtCodePoints() = runTest {
        val grader = grader { json(grade("done", 3, 4, "[]", "Great.")) }
        val text = "a".repeat(3_999) + "\uD83D\uDE00" + "b"

        grader.grade(r, e1, text, "typed")

        val sentText = LearnJson.parseToJsonElement(sent.single().body).jsonObject["answer_text"]!!.jsonPrimitive.content
        assertEquals("a".repeat(3_999) + "\uD83D\uDE00", sentText)
        assertEquals("ab", cutCodePoints("ab", 4_000))
        assertEquals("\uD83D\uDE00", cutCodePoints("\uD83D\uDE00\uD83D\uDE00", 1))
    }

    @Test
    fun fr15_gradeTextIsShownAsPlainText() {
        assertEquals("a b c", plainGradeText("a\nb\u202E c\u200B", 100))
        assertEquals("ab", plainGradeText("  ab  ", 100))
        assertEquals("ab", plainGradeText("abc", 2))
    }
}
