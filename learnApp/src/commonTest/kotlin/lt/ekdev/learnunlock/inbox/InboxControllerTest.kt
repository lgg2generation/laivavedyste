package lt.ekdev.learnunlock.inbox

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
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.settings.CredentialStore
import lt.ekdev.learnunlock.domain.inbox.InboxAction
import lt.ekdev.learnunlock.domain.inbox.InboxEvent
import lt.ekdev.learnunlock.domain.inbox.InboxPhase
import lt.ekdev.learnunlock.domain.inbox.InboxState
import lt.ekdev.learnunlock.domain.inbox.inboxRowLines
import lt.ekdev.learnunlock.domain.settings.Credentials
import lt.ekdev.learnunlock.sync.FakeCredentialStore
import lt.ekdev.learnunlock.testing.StandardInbox
import lt.ekdev.learnunlock.testing.StandardInbox.D
import lt.ekdev.learnunlock.testing.StandardInbox.M
import lt.ekdev.learnunlock.testing.StandardInbox.P
import lt.ekdev.learnunlock.text.Strings

/**
 * A scripted inbox backend on Ktor's MockEngine. Every request is recorded (with its body)
 * before it is answered, so a test can wait for it; [holdPosts] makes POSTs wait, and
 * [holdGets] makes each GET wait for its own answer in [heldGets] (null: network error).
 */
class InboxBackend {
    class Seen(val request: HttpRequestData, val body: ByteArray)

    val seen = MutableStateFlow<List<Seen>>(emptyList())

    var inbox: String = StandardInbox.standard
    var getStatus: HttpStatusCode = HttpStatusCode.OK
    var getFails = false
    var holdGets = false
    val heldGets = MutableStateFlow<List<CompletableDeferred<Pair<HttpStatusCode, String>?>>>(emptyList())

    var holdPosts: CompletableDeferred<Unit>? = null

    /** A gate per POST path (null: answer at once), so a test can release one action at a time. */
    var holdPostFor: (path: String) -> CompletableDeferred<Unit>? = { null }

    /** The answer to a POST to [path]; null throws a network error. */
    var postAnswer: (path: String) -> Pair<HttpStatusCode, String>? = { path ->
        HttpStatusCode.OK to StandardInbox.lesson(path.split('/')[2], "Approved", "2026-12-01T10:00:00Z", status = "active")
    }

    val engine = MockEngine { request ->
        seen.update { it + Seen(request, request.body.toByteArray()) }
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        if (request.method == HttpMethod.Post) {
            holdPosts?.await()
            holdPostFor(request.url.encodedPath)?.await()
            val (status, body) = postAnswer(request.url.encodedPath) ?: throw RuntimeException("network down: ${request.url}")
            return@MockEngine respond(body, status, json)
        }
        if (holdGets) {
            val answer = CompletableDeferred<Pair<HttpStatusCode, String>?>()
            heldGets.update { it + answer }
            val (status, body) = answer.await() ?: throw RuntimeException("network down: ${request.url}")
            return@MockEngine respond(body, status, json)
        }
        if (getFails) throw RuntimeException("network down: ${request.url}")
        respond(inbox, getStatus, json)
    }

    fun posts() = seen.value.filter { it.request.method == HttpMethod.Post }
    fun gets() = seen.value.filter { it.request.method == HttpMethod.Get }
}

/** A credential store that can be emptied or made to throw after the first load. */
private class SwitchableCredentials(var stored: Credentials?, var fail: Boolean = false) : CredentialStore {
    override suspend fun load(): Credentials? {
        if (fail) throw IllegalStateException("keystore unavailable")
        return stored
    }
    override suspend fun save(credentials: Credentials) { stored = credentials }
    override suspend fun clear() { stored = null }
}

/** FR-22: the inbox controller over LearnApi on a MockEngine. */
class InboxControllerTest {

    private val creds = Credentials(StandardInbox.URL, StandardInbox.TOKEN)

    private class Setup(val backend: InboxBackend, val controller: InboxController) {
        var syncs = 0
        val state: StateFlow<InboxState> get() = controller.state
        val ids: List<String> get() = assertIs<InboxPhase.Loaded>(state.value.phase).entries.map { it.id }
    }

    private fun TestScope.setup(
        store: CredentialStore = FakeCredentialStore(creds),
        countInbox: suspend () -> Int = { 0 },
    ): Setup {
        val backend = InboxBackend()
        lateinit var s: Setup
        val controller = InboxController(LearnApi(backend.engine), store, backgroundScope, { s.syncs++ }, countInbox)
        s = Setup(backend, controller)
        return s
    }

    private suspend fun Setup.until(predicate: (InboxState) -> Boolean): InboxState = state.first(predicate)

    private suspend fun Setup.load(): InboxState {
        controller.send(InboxEvent.Load)
        return until { (it.phase as? InboxPhase.Loaded)?.refreshing == false }
    }

    private suspend fun Setup.drained() = until { it.pending.isEmpty() }

    /** Lets work on other threads (the MockEngine) finish when a test checks that nothing happens. */
    private suspend fun TestScope.settle() {
        repeat(10) {
            testScheduler.advanceUntilIdle()
            withContext(Dispatchers.Default) { delay(10) }
        }
        testScheduler.advanceUntilIdle()
    }

    @Test
    fun fr22_inboxIsLoadedWithTheStoredToken() = runTest {
        val s = setup()

        val state = s.load()

        val r = s.backend.seen.value.single().request
        assertEquals(HttpMethod.Get, r.method)
        assertEquals("${StandardInbox.URL}/inbox", r.url.toString())
        assertEquals("Bearer ${StandardInbox.TOKEN}", r.headers[HttpHeaders.Authorization])
        val loaded = assertIs<InboxPhase.Loaded>(state.phase)
        assertEquals(listOf(M, P, D), loaded.entries.map { it.id })
        assertEquals(StandardInbox.pCards, loaded.entries[1].cards.map { it.id })
        assertEquals(8, loaded.entries[1].ingest?.relevance)
        assertNull(loaded.readingId)
    }

    @Test
    fun fr22_approveOfTheDigestDoesNothing() = runTest {
        val s = setup()
        val before = s.load()

        s.controller.send(InboxEvent.Act(D, InboxAction.APPROVE))
        settle()

        assertEquals(before, s.state.value)
        assertTrue(s.backend.posts().isEmpty())
    }

    @Test
    fun fr22_approveIsOneTapAndTheEntryLeavesAtOnce() = runTest {
        val s = setup()
        s.load()
        val gate = CompletableDeferred<Unit>()
        s.backend.holdPosts = gate

        s.controller.send(InboxEvent.Act(P, InboxAction.APPROVE))

        assertEquals(listOf(M, D), s.ids)
        s.backend.seen.first { list -> list.any { it.request.method == HttpMethod.Post } }
        val post = s.backend.posts().single()
        assertEquals("${StandardInbox.URL}/inbox/$P/approve", post.request.url.toString())
        assertEquals("Bearer ${StandardInbox.TOKEN}", post.request.headers[HttpHeaders.Authorization])
        assertEquals(0, post.body.size)
        assertEquals(0, s.syncs)

        gate.complete(Unit)
        s.drained()

        assertEquals(listOf(M, D), s.ids)
        assertNull(s.state.value.message)
        assertEquals(1, s.syncs)
    }

    @Test
    fun fr22_archiveFromTheReadingView() = runTest {
        val s = setup()
        s.load()
        s.controller.send(InboxEvent.Open(P))
        assertEquals(P, (s.state.value.phase as InboxPhase.Loaded).readingId)

        s.controller.send(InboxEvent.Act(P, InboxAction.ARCHIVE))

        assertNull((s.state.value.phase as InboxPhase.Loaded).readingId)
        assertEquals(listOf(M, D), s.ids)
        s.drained()
        assertEquals("/inbox/$P/archive", s.backend.posts().single().request.url.encodedPath)
        assertEquals(1, s.syncs)
    }

    @Test
    fun fr22_aFailedTapPutsTheDraftBack() = runTest {
        val cases: List<Pair<Pair<HttpStatusCode, String>?, String>> = listOf(
            null to Strings.inboxActionOffline,
            (HttpStatusCode.InternalServerError to "{}") to Strings.inboxServerError,
            (HttpStatusCode.Unauthorized to "{}") to Strings.inboxUnauthorized,
            (HttpStatusCode.UnprocessableEntity to """{"detail":[{"loc":["path","lesson_id"]}]}""") to Strings.inboxBadResponse,
        )
        for ((answer, message) in cases) {
            val s = setup()
            s.load()
            s.backend.postAnswer = { answer }

            s.controller.send(InboxEvent.Act(P, InboxAction.APPROVE))
            s.drained()

            assertEquals(listOf(M, P, D), s.ids)
            assertEquals(message, s.state.value.message)
            assertEquals(0, s.syncs)
        }
    }

    @Test
    fun fr22_aDraftAlreadyHandledElsewhereStaysGone() = runTest {
        val runs = listOf(
            Triple(P, InboxAction.APPROVE, HttpStatusCode.Conflict to """{"detail": "lesson is not in the inbox"}"""),
            Triple(M, InboxAction.ARCHIVE, HttpStatusCode.NotFound to """{"detail": "not found"}"""),
        )
        for ((id, action, answer) in runs) {
            val s = setup()
            s.load()
            s.backend.postAnswer = { answer }

            s.controller.send(InboxEvent.Act(id, action))
            s.drained()

            assertFalse(id in s.ids)
            assertEquals(Strings.inboxAlreadyHandled, s.state.value.message)
            assertEquals(1, s.syncs)
        }
    }

    @Test
    fun fr22_aDoubleTapSendsOneRequest() = runTest {
        val s = setup()
        s.load()
        s.backend.holdPosts = CompletableDeferred()

        s.controller.send(InboxEvent.Act(P, InboxAction.APPROVE))
        s.controller.send(InboxEvent.Act(P, InboxAction.APPROVE))
        s.controller.send(InboxEvent.Act(P, InboxAction.ARCHIVE))
        s.backend.seen.first { list -> list.any { it.request.method == HttpMethod.Post } }
        settle()

        assertEquals(listOf("/inbox/$P/approve"), s.backend.posts().map { it.request.url.encodedPath })
        s.backend.holdPosts?.complete(Unit)
        s.drained()
    }

    @Test
    fun fr22_oneSyncAfterSeveralTaps() = runTest {
        val s = setup()
        s.load()
        val gateP = CompletableDeferred<Unit>()
        val gateM = CompletableDeferred<Unit>()
        s.backend.holdPostFor = { path -> if (P in path) gateP else gateM }
        s.controller.send(InboxEvent.Act(P, InboxAction.APPROVE))
        s.controller.send(InboxEvent.Act(M, InboxAction.ARCHIVE))
        s.backend.seen.first { list -> list.count { it.request.method == HttpMethod.Post } == 2 }
        assertEquals(0, s.syncs)

        // The first answer arrives while the second action is still in flight: no sync yet.
        gateP.complete(Unit)
        s.until { P !in it.pending }
        assertEquals(setOf(M), s.state.value.pending.keys)
        assertEquals(0, s.syncs)

        gateM.complete(Unit)
        s.drained()

        assertEquals(1, s.syncs)
        assertEquals(listOf(D), s.ids)

        val t = setup()
        t.load()
        t.controller.send(InboxEvent.Act(P, InboxAction.APPROVE))
        t.drained()
        assertEquals(1, t.syncs)
        t.backend.postAnswer = { null }
        t.controller.send(InboxEvent.Act(M, InboxAction.ARCHIVE))
        t.drained()
        assertEquals(1, t.syncs)
        assertEquals(listOf(M, D), t.ids)
        assertEquals(Strings.inboxActionOffline, t.state.value.message)
    }

    @Test
    fun fr22_reloadingDoesNotBringBackADraftInFlight() = runTest {
        val s = setup()
        s.load()
        val gate = CompletableDeferred<Unit>()
        s.backend.holdPosts = gate
        s.controller.send(InboxEvent.Act(P, InboxAction.APPROVE))

        s.load()

        assertEquals(listOf(M, D), s.ids)
        s.backend.postAnswer = { HttpStatusCode.InternalServerError to "{}" }
        gate.complete(Unit)
        s.drained()
        assertEquals(listOf(M, P, D), s.ids)
    }

    @Test
    fun fr22_refreshKeepsTheListAndAppliesOnlyTheLatestAnswer() = runTest {
        val s = setup()
        s.load()
        s.backend.holdGets = true

        s.controller.send(InboxEvent.Load)
        s.controller.send(InboxEvent.Load)
        val held = s.backend.heldGets.first { it.size == 2 }

        assertEquals(listOf(M, P, D), s.ids)
        assertTrue((s.state.value.phase as InboxPhase.Loaded).refreshing)
        held[1].complete(HttpStatusCode.OK to StandardInbox.list(StandardInbox.m))
        s.until { (it.phase as? InboxPhase.Loaded)?.refreshing == false }
        assertEquals(listOf(M), s.ids)
        held[0].complete(HttpStatusCode.OK to StandardInbox.standard)
        settle()
        assertEquals(listOf(M), s.ids)

        val t = setup()
        t.load()
        t.backend.getFails = true
        t.load()
        assertEquals(listOf(M, P, D), t.ids)
        assertEquals(Strings.inboxOffline, t.state.value.message)
    }

    @Test
    fun fr22_anActionWithoutCredentialsPutsTheDraftBack() = runTest {
        for (failing in listOf(false, true)) {
            val store = SwitchableCredentials(creds)
            val s = setup(store = store)
            s.load()
            if (failing) store.fail = true else store.stored = null

            s.controller.send(InboxEvent.Act(P, InboxAction.APPROVE))
            s.drained()

            assertTrue(s.backend.posts().isEmpty())
            assertEquals(listOf(M, P, D), s.ids)
            assertEquals(Strings.inboxNotConfigured, s.state.value.message)
            assertEquals(0, s.syncs)
        }
    }

    @Test
    fun fr22_offlineNotConfiguredTokenRefused() = runTest {
        val s = setup()
        s.backend.getFails = true
        s.controller.send(InboxEvent.Load)
        assertEquals(InboxPhase.Failed(Strings.inboxOffline), s.until { it.phase is InboxPhase.Failed }.phase)
        s.backend.getFails = false
        assertEquals(listOf(M, P, D), assertIs<InboxPhase.Loaded>(s.load().phase).entries.map { it.id })

        val none = setup(store = FakeCredentialStore(null))
        none.controller.send(InboxEvent.Load)
        none.until { it.phase == InboxPhase.NotConfigured }
        settle()
        assertTrue(none.backend.seen.value.isEmpty())

        val throwing = setup(store = SwitchableCredentials(creds, fail = true))
        throwing.controller.send(InboxEvent.Load)
        throwing.until { it.phase == InboxPhase.NotConfigured }

        for ((status, message) in listOf(HttpStatusCode.Unauthorized to Strings.inboxUnauthorized, HttpStatusCode.ServiceUnavailable to Strings.inboxServerError)) {
            val t = setup()
            t.backend.getStatus = status
            t.controller.send(InboxEvent.Load)
            assertEquals(InboxPhase.Failed(message), t.until { it.phase is InboxPhase.Failed }.phase)
        }
    }

    @Test
    fun fr22_serverIdsAreCheckedBeforeTheyBecomePaths() = runTest {
        val bad = listOf(
            StandardInbox.entry(StandardInbox.lesson("../reviews", "x", "2026-12-01T10:00:00Z")),
            StandardInbox.entry(StandardInbox.lesson(P, "x", "2026-12-01T10:00:00Z"), cards = listOf(StandardInbox.card("ABC", P))),
            StandardInbox.entry(StandardInbox.lesson("A2000000-0000-4000-8000-00000000000B", "x", "2026-12-01T10:00:00Z")),
            StandardInbox.entry(StandardInbox.lesson(P, "x", "yesterday")),
        )
        for (entry in bad) {
            val s = setup()
            s.backend.inbox = StandardInbox.list(StandardInbox.m, entry)
            s.controller.send(InboxEvent.Load)
            assertEquals(InboxPhase.Failed(Strings.inboxBadResponse), s.until { it.phase is InboxPhase.Failed }.phase)
            s.controller.send(InboxEvent.Act(M, InboxAction.ARCHIVE))
            settle()
            assertTrue(s.backend.posts().isEmpty())
        }
    }

    @Test
    fun fr22_inboxTextNeverHoldsTheToken() = runTest {
        val token = StandardInbox.TOKEN
        val states = mutableListOf<InboxState>()
        fun checkNoToken(s: Setup) {
            for (state in states + s.state.value) {
                assertFalse(token in state.toString())
                assertFalse(token in state.message.orEmpty())
                val phase = state.phase
                if (phase is InboxPhase.Failed) assertFalse(token in phase.message)
                if (phase is InboxPhase.Loaded) {
                    phase.entries.forEach { e -> inboxRowLines(e, StandardInbox.vilnius).all.forEach { assertFalse(token in it) } }
                }
            }
        }
        val answers: List<Pair<HttpStatusCode, String>?> = listOf(
            HttpStatusCode.Unauthorized to """{"detail":"bad token $token"}""",
            null,
            HttpStatusCode.InternalServerError to """{"detail":"$token"}""",
        )
        for (answer in answers) {
            val s = setup()
            backgroundScope.launch { s.state.collect { states += it } }
            s.load()
            s.backend.postAnswer = { answer }
            s.controller.send(InboxEvent.Act(P, InboxAction.APPROVE))
            s.drained()
            if (answer == null) s.backend.getFails = true else s.backend.getStatus = answer.first
            s.backend.inbox = answer?.second ?: "[]"
            s.load()
            checkNoToken(s)

            val fresh = setup()
            backgroundScope.launch { fresh.state.collect { states += it } }
            if (answer == null) fresh.backend.getFails = true else fresh.backend.getStatus = answer.first
            fresh.backend.inbox = answer?.second ?: "[]"
            fresh.controller.send(InboxEvent.Load)
            fresh.until { it.phase is InboxPhase.Failed }
            checkNoToken(fresh)
        }
    }

    @Test
    fun fr22_refreshCountKeepsTheLastCountWhenTheStoreFails() = runTest {
        var next: Int? = 3
        val s = setup(countInbox = { next ?: throw IllegalStateException("db closed") })
        assertEquals(0, s.controller.count.value)

        s.controller.refreshCount()
        assertEquals(3, s.controller.count.value)
        next = null
        s.controller.refreshCount()
        assertEquals(3, s.controller.count.value)
    }
}
