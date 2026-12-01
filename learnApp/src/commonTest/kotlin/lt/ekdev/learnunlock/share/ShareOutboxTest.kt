package lt.ekdev.learnunlock.share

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
import kotlin.test.assertFalse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.local.inMemoryDriver
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.remote.LearnJson
import lt.ekdev.learnunlock.data.remote.TestJson
import lt.ekdev.learnunlock.domain.settings.Credentials
import lt.ekdev.learnunlock.domain.share.MAX_PENDING_SHARES
import lt.ekdev.learnunlock.domain.share.SaveReason
import lt.ekdev.learnunlock.domain.share.ShareQueue
import lt.ekdev.learnunlock.domain.share.ShareResult
import lt.ekdev.learnunlock.domain.share.shareToast
import lt.ekdev.learnunlock.domain.sync.SyncStatus
import lt.ekdev.learnunlock.sync.FakeCredentialStore
import lt.ekdev.learnunlock.testing.TestClock

/** FR-12: the share outbox on the in-memory store against a MockEngine backend. */
class ShareOutboxTest {

    private val token = "Tq7_secretTokenValue-ABCDEFGHIJ0123456789"
    private val base = "http://minipc.tail1234.ts.net:8000"
    private val clock = TestClock(Instant.parse("2026-12-01T06:00:00Z"))

    /**
     * Answers `POST /ingest` from [answers] in order (a null entry throws a network error);
     * when empty, [default] (null: a network error). [gate], when set, holds each answer.
     */
    private class Backend {
        val requests = mutableListOf<HttpRequestData>()
        val bodies = mutableListOf<String>()
        val answers = ArrayDeque<Pair<HttpStatusCode, String>?>()
        var default: Pair<HttpStatusCode, String>? = null
        var gate: CompletableDeferred<Unit>? = null

        val engine = MockEngine { request ->
            requests += request
            bodies += request.body.toByteArray().decodeToString()
            gate?.await()
            val answer = if (answers.isEmpty()) default else answers.removeFirst()
            answer ?: throw RuntimeException("network down: ${request.url}")
            respond(answer.second, answer.first, headersOf(HttpHeaders.ContentType, "application/json"))
        }

        fun urls(): List<String> = bodies.map { LearnJson.parseToJsonElement(it).jsonObject["url"]!!.jsonPrimitive.content }
    }

    private val created = HttpStatusCode.Created to TestJson.ingestResult(created = true)
    private val known = HttpStatusCode.OK to TestJson.ingestResult(created = false)

    private class Setup(val store: LocalStore, val backend: Backend, val creds: FakeCredentialStore, val outbox: ShareOutbox)

    private fun TestScope.setup(
        creds: FakeCredentialStore = FakeCredentialStore(Credentials(base, token)),
        scope: CoroutineScope = backgroundScope,
    ): Setup {
        val store = LocalStore(inMemoryDriver(), StandardTestDispatcher(testScheduler))
        val backend = Backend()
        val outbox = ShareOutbox(store, LearnApi(backend.engine), creds, clock, scope)
        return Setup(store, backend, creds, outbox)
    }

    private suspend fun Setup.queue(): ShareQueue = ShareQueue.decode(store.metaValue(ShareOutbox.OUTBOX_KEY))
    private suspend fun Setup.queuedUrls(): List<String> = queue().items.map { it.url }
    private suspend fun Setup.rejectedMeta(): String? = store.metaValue(ShareOutbox.REJECTED_KEY)

    @Test
    fun fr12_aShareIsSentToTheIngestWebhook() = runTest {
        val s = setup()
        s.backend.answers += created

        val result = s.outbox.submit("MCP update https://www.anthropic.com/news/mcp", "MCP spec change")

        assertEquals(ShareResult.Sent, result)
        val r = s.backend.requests.single()
        assertEquals(HttpMethod.Post, r.method)
        assertEquals("$base/ingest", r.url.toString())
        assertEquals("Bearer $token", r.headers[HttpHeaders.Authorization])
        assertEquals("""{"url":"https://www.anthropic.com/news/mcp","note":"MCP spec change"}""", s.backend.bodies.single())
        assertEquals(emptyList(), s.queuedUrls())
    }

    @Test
    fun fr12_aLinkTheBackendAlreadyHas() = runTest {
        val s = setup()
        s.backend.answers += known

        val result = s.outbox.submit("https://example.org/a", null)

        assertEquals("""{"url":"https://example.org/a"}""", s.backend.bodies.single())
        assertEquals(ShareResult.AlreadyQueued, result)
        assertEquals(emptyList(), s.queuedUrls())
    }

    @Test
    fun fr12_offlineSharesWaitAndGoOutAfterTheNextSync() = runTest {
        // The follower runs in the test's own scope (cancelled at the end), so advanceUntilIdle
        // starts it before the status changes; background work would not be waited for.
        val s = setup(scope = this)
        // default null: every request is a network error

        val r1 = s.outbox.submit("https://a.example/1", null)
        assertEquals(1, s.backend.requests.size)
        val r2 = s.outbox.submit("https://a.example/2", null)

        assertEquals(ShareResult.Saved(SaveReason.OFFLINE), r1)
        assertEquals(ShareResult.Saved(SaveReason.OFFLINE), r2)
        // The second submit's flush stops at /1 (still offline): one request each.
        assertEquals(2, s.backend.requests.size)
        assertEquals(listOf("https://a.example/1", "https://a.example/2"), s.queuedUrls())

        val status = MutableStateFlow(SyncStatus(configured = true, lastSyncAt = null))
        val follower = s.outbox.followSyncs(status)
        advanceUntilIdle()
        assertEquals(2, s.backend.requests.size, "starting to follow sends nothing")

        s.backend.default = created
        status.value = status.value.copy(lastSyncAt = Instant.parse("2026-12-01T07:00:00Z"))
        // The engine answers on its own thread: wait for the follower's flush to empty the outbox.
        s.outbox.counts.first { it.pending == 0 }

        assertEquals(listOf("https://a.example/1", "https://a.example/1", "https://a.example/1", "https://a.example/2"), s.backend.urls())
        assertEquals(emptyList(), s.queuedUrls())
        follower.cancel()
    }

    @Test
    fun fr12_refusedLinksAreDroppedAndCountedTransientErrorsKeepTheOrder() = runTest {
        val s = setup()
        s.backend.default = null
        for (n in 1..3) s.outbox.submit("https://a.example/$n", null)
        s.backend.requests.clear()
        s.backend.bodies.clear()

        s.backend.answers += HttpStatusCode.UnprocessableEntity to """{"detail":[{"loc":["body","url"]}]}"""
        s.backend.answers += HttpStatusCode.ServiceUnavailable to "{}"
        val first = s.outbox.flush()

        assertEquals(listOf("https://a.example/1", "https://a.example/2"), s.backend.urls())
        assertEquals(listOf("https://a.example/2", "https://a.example/3"), s.queuedUrls())
        assertEquals("1", s.rejectedMeta())
        assertEquals(SaveReason.OFFLINE, first.stoppedBy)
        assertEquals(1, first.refused)

        s.backend.requests.clear()
        s.backend.bodies.clear()
        s.backend.answers += created
        s.backend.answers += HttpStatusCode.Unauthorized to """{"detail":"bad token"}"""
        val second = s.outbox.flush()

        assertEquals(listOf("https://a.example/2", "https://a.example/3"), s.backend.urls())
        assertEquals(listOf("https://a.example/3"), s.queuedUrls())
        assertEquals(SaveReason.UNAUTHORIZED, second.stoppedBy)
        assertEquals(1, second.sent)
        assertEquals(ShareCounts(pending = 1, rejected = 1), s.outbox.counts.value)
    }

    @Test
    fun fr12_aRefusedShareSaysSo() = runTest {
        val s = setup()
        s.backend.answers += HttpStatusCode.Conflict to """{"detail":{"code":"x"}}"""

        assertEquals(ShareResult.Rejected, s.outbox.submit("https://example.org/a", null))
        assertEquals(emptyList(), s.queuedUrls())
        assertEquals("1", s.rejectedMeta())
    }

    @Test
    fun fr12_nothingToSendWithoutSettingsOrALink() = runTest {
        val s = setup(FakeCredentialStore())

        assertEquals(ShareResult.Saved(SaveReason.NOT_CONFIGURED), s.outbox.submit("https://example.org/a", null))
        assertEquals(0, s.backend.requests.size)
        assertEquals(listOf("https://example.org/a"), s.queuedUrls())

        s.creds.stored = Credentials(base, token)
        val before = s.store.metaValue(ShareOutbox.OUTBOX_KEY)
        assertEquals(ShareResult.NoLink, s.outbox.submit("just text", "Title"))
        assertEquals(0, s.backend.requests.size)
        assertEquals(before, s.store.metaValue(ShareOutbox.OUTBOX_KEY))
    }

    @Test
    fun fr12_onStoredIsCalledOnceTheShareIsStored() = runTest {
        val s = setup()
        s.backend.default = created
        var storedSeen: List<String>? = null
        var calls = 0

        s.outbox.submit("https://example.org/a", null, onStored = {
            calls++
            storedSeen = s.backend.requests.map { it.url.toString() }
        })

        assertEquals(1, calls)
        assertEquals(emptyList(), storedSeen, "onStored runs before the send")

        var noLinkCalls = 0
        s.outbox.submit("nothing", null, onStored = { noLinkCalls++ })
        assertEquals(1, noLinkCalls)
    }

    @Test
    fun fr12_theOutboxIsBoundedAndDeduplicated() = runTest {
        val s = setup()
        s.backend.default = null
        for (n in 1..MAX_PENDING_SHARES) s.outbox.submit("https://a.example/$n", null)
        assertEquals(MAX_PENDING_SHARES, s.queue().items.size)
        s.backend.requests.clear()
        s.backend.bodies.clear()

        val r51 = s.outbox.submit("https://a.example/51", null)
        assertEquals(ShareResult.Full, r51)
        assertEquals(listOf("https://a.example/1"), s.backend.urls(), "one send attempt, for the first waiting item")
        assertFalse("https://a.example/51" in s.queuedUrls())

        val again = s.outbox.submit("https://a.example/1", null)
        assertEquals(ShareResult.Saved(SaveReason.OFFLINE), again)
        assertEquals(MAX_PENDING_SHARES, s.queue().items.size)
        assertEquals(1, s.queuedUrls().count { it == "https://a.example/1" })

        s.backend.default = created
        val r52 = s.outbox.submit("https://a.example/52", null)
        assertEquals(ShareResult.Sent, r52)
        assertEquals(emptyList(), s.queuedUrls())
    }

    @Test
    fun fr12_oneSendAtATime() = runTest {
        val s = setup(FakeCredentialStore())
        s.outbox.submit("https://example.org/a", null) // not configured: stored, not sent
        s.creds.stored = Credentials(base, token)
        val gate = CompletableDeferred<Unit>()
        s.backend.gate = gate
        s.backend.default = created

        val a = async { s.outbox.flush() }
        val b = async { s.outbox.flush() }
        runCurrent()
        advanceUntilIdle()
        gate.complete(Unit)
        a.await()
        b.await()

        assertEquals(1, s.backend.requests.size)
        assertEquals(listOf("https://example.org/a"), s.backend.urls())
        assertEquals(emptyList(), s.queuedUrls())
    }

    @Test
    fun fr12_aDamagedOutboxIsNotFatal() = runTest {
        val s = setup()
        s.store.putMeta(ShareOutbox.OUTBOX_KEY, "garbage")

        val result = s.outbox.submit("https://example.org/a", null)

        assertEquals(ShareResult.Saved(SaveReason.OFFLINE), result)
        assertEquals(listOf("https://example.org/a"), s.queuedUrls())
    }

    @Test
    fun fr12_theTokenStaysOutOfStoredAndShownText() = runTest {
        val s = setup()
        s.backend.default = null
        s.outbox.submit("https://a.example/1", null)
        s.outbox.submit("https://a.example/2", null)

        s.backend.answers += HttpStatusCode.InternalServerError to """{"detail":"$token"}"""
        val f1 = s.outbox.flush()
        s.backend.answers += HttpStatusCode.UnprocessableEntity to """{"detail":{"code":"$token"}}"""
        s.backend.answers += null
        val f2 = s.outbox.flush()
        val result = s.outbox.submit("https://a.example/3", null)

        val texts = listOf(
            s.store.metaValue(ShareOutbox.OUTBOX_KEY).orEmpty(),
            s.rejectedMeta().orEmpty(),
            f1.toString(),
            f2.toString(),
            result.toString(),
            shareToast(result),
            s.outbox.counts.value.toString(),
        )
        for (t in texts) assertFalse(token in t, "token in: $t")
        assertEquals(ShareResult.Saved(SaveReason.OFFLINE), result)
    }
}
