package lt.ekdev.learnunlock.data.remote

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.domain.inbox.InboxEntry
import lt.ekdev.learnunlock.domain.settings.Credentials
import lt.ekdev.learnunlock.testing.StandardInbox
import lt.ekdev.learnunlock.testing.StandardInbox.D
import lt.ekdev.learnunlock.testing.StandardInbox.M
import lt.ekdev.learnunlock.testing.StandardInbox.P

/** FR-22: the inbox routes of the HTTP client against Ktor's MockEngine. */
class InboxApiTest {

    private val creds = Credentials(StandardInbox.URL, StandardInbox.TOKEN)
    private val requests = mutableListOf<HttpRequestData>()
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun api(status: HttpStatusCode = HttpStatusCode.OK, body: String = "{}", fail: Boolean = false) =
        LearnApi(
            MockEngine { request ->
                requests += request
                if (fail) throw RuntimeException("network down: ${request.url}")
                respond(body, status, json)
            },
        )

    private fun entries(outcome: ApiOutcome<List<InboxEntry>>): List<InboxEntry> =
        assertIs<ApiOutcome.Ok<List<InboxEntry>>>(outcome).value

    @Test
    fun fr22_inboxIsLoadedInOrderWithTheBearerToken() = runTest {
        val api = api(body = StandardInbox.standard)

        val list = entries(api.inbox(creds))

        assertEquals(listOf(M, P, D), list.map { it.id })
        val p = list[1]
        assertEquals(StandardInbox.pCards, p.cards.map { it.id })
        assertEquals(listOf("stdio", "HTTP+SSE", "gRPC"), p.cards[3].options)
        assertEquals("stdio", p.cards[3].answer)
        assertEquals(8, p.ingest?.relevance)
        assertEquals("MCP spec change", p.ingest?.reason)
        assertEquals("https://Example.com/mcp", p.ingest?.url)
        assertEquals(Instant.parse("2026-12-01T10:00:00Z"), p.createdAt)
        assertNull(list[0].ingest)
        assertNull(list[2].ingest)
        assertEquals("Skipped in 2026-W49", list[2].title)
        val r = requests.single()
        assertEquals(HttpMethod.Get, r.method)
        assertEquals("/inbox", r.url.encodedPath)
        assertEquals("minipc.tail1234.ts.net", r.url.host)
        assertEquals(8000, r.url.port)
        assertEquals("Bearer ${StandardInbox.TOKEN}", r.headers[HttpHeaders.Authorization])
    }

    @Test
    fun fr22_approveAndArchivePostWithoutBody() = runTest {
        val api = api(body = StandardInbox.lesson(P, "MCP", "2026-12-01T10:00:00Z", status = "active"))

        assertIs<ApiOutcome.Ok<Unit>>(api.approveInbox(creds, P))
        assertIs<ApiOutcome.Ok<Unit>>(api.archiveInbox(creds, M))

        assertEquals(listOf("/inbox/$P/approve", "/inbox/$M/archive"), requests.map { it.url.encodedPath })
        for (r in requests) {
            assertEquals(HttpMethod.Post, r.method)
            assertEquals("Bearer ${StandardInbox.TOKEN}", r.headers[HttpHeaders.Authorization])
            assertEquals(0, r.body.toByteArray().size)
            assertNull(r.body.contentType)
            assertNull(r.headers[HttpHeaders.ContentType])
        }
    }

    @Test
    fun fr22_actionStatusMapsToOutcome() = runTest {
        assertIs<ApiOutcome.Ok<Unit>>(api(HttpStatusCode.OK).approveInbox(creds, P))
        val conflict = api(HttpStatusCode.Conflict, """{"detail": "lesson is not in the inbox"}""").approveInbox(creds, P)
        assertEquals(409, assertIs<ApiOutcome.Rejected>(conflict).status)
        assertEquals(ApiOutcome.Unauthorized, api(HttpStatusCode.Unauthorized).archiveInbox(creds, P))
        assertEquals(ApiOutcome.ServerError, api(HttpStatusCode.InternalServerError).archiveInbox(creds, P))
        assertEquals(ApiOutcome.Offline, api(fail = true).approveInbox(creds, P))
        assertEquals(ApiOutcome.BadResponse, api(HttpStatusCode.Found).approveInbox(creds, P))
        assertEquals(ApiOutcome.BadResponse, api(HttpStatusCode.Found).inbox(creds))
    }

    @Test
    fun fr22_serverIdsAreCheckedBeforeTheyBecomePaths() = runTest {
        val upper = "A2000000-0000-4000-8000-00000000000B"
        val bad = listOf(
            StandardInbox.entry(StandardInbox.lesson("../reviews", "x", "2026-12-01T10:00:00Z")),
            StandardInbox.entry(StandardInbox.lesson(P, "x", "2026-12-01T10:00:00Z"), cards = listOf(StandardInbox.card("ABC", P))),
            StandardInbox.entry(StandardInbox.lesson(upper, "x", "2026-12-01T10:00:00Z")),
            StandardInbox.entry(StandardInbox.lesson(P, "x", "yesterday")),
        )
        for (entry in bad) {
            val outcome = api(body = StandardInbox.list(StandardInbox.m, entry)).inbox(creds)
            assertEquals(ApiOutcome.BadResponse, outcome, entry)
        }
        assertTrue(requests.none { it.method == HttpMethod.Post })
    }

    @Test
    fun fr22_duplicateIdsAreABadResponse() = runTest {
        val c1 = StandardInbox.pCards[0]
        val twiceTheSameLesson = StandardInbox.list(StandardInbox.m, StandardInbox.p, StandardInbox.m)
        val twiceTheSameCard = StandardInbox.list(
            StandardInbox.entry(
                StandardInbox.lesson(P, "x", "2026-12-01T10:00:00Z"),
                cards = listOf(StandardInbox.card(c1, P), StandardInbox.card(c1, P)),
            ),
        )
        assertEquals(ApiOutcome.BadResponse, api(body = twiceTheSameLesson).inbox(creds))
        assertEquals(ApiOutcome.BadResponse, api(body = twiceTheSameCard).inbox(creds))
        // The same card id in two different entries is not this answer's problem: each list keys its own cards.
        val sameCardTwoEntries = StandardInbox.list(
            StandardInbox.entry(StandardInbox.lesson(M, "a", "2026-12-01T11:00:00Z"), cards = listOf(StandardInbox.card(c1, M))),
            StandardInbox.entry(StandardInbox.lesson(P, "b", "2026-12-01T10:00:00Z"), cards = listOf(StandardInbox.card(c1, P))),
        )
        assertEquals(listOf(M, P), entries(api(body = sameCardTwoEntries).inbox(creds)).map { it.id })
    }

    @Test
    fun fr22_unknownFieldsAreIgnored() = runTest {
        val withExtra = StandardInbox.p.dropLast(1) + ""","future_field":{"a":1}}"""
        val list = entries(api(body = StandardInbox.list(withExtra)).inbox(creds))
        assertEquals(listOf(P), list.map { it.id })
    }

    @Test
    fun fr22_actionWithABadIdSendsNothing() = runTest {
        val api = api()
        for (id in listOf("../reviews", "A2000000-0000-4000-8000-00000000000B")) {
            assertEquals(ApiOutcome.BadResponse, api.approveInbox(creds, id))
            assertEquals(ApiOutcome.BadResponse, api.archiveInbox(creds, id))
        }
        assertTrue(requests.isEmpty())
    }
}
