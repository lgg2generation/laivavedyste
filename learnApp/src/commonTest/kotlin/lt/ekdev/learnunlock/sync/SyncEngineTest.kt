package lt.ekdev.learnunlock.sync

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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.local.StoredCard
import lt.ekdev.learnunlock.data.local.StoredLesson
import lt.ekdev.learnunlock.data.local.StoredTopic
import lt.ekdev.learnunlock.data.local.inMemoryDriver
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.remote.LearnJson
import lt.ekdev.learnunlock.data.remote.TestJson
import lt.ekdev.learnunlock.data.settings.CredentialStorageException
import lt.ekdev.learnunlock.data.settings.CredentialStore
import lt.ekdev.learnunlock.domain.fsrs.CardState
import lt.ekdev.learnunlock.domain.fsrs.Fsrs
import lt.ekdev.learnunlock.domain.fsrs.FsrsCard
import lt.ekdev.learnunlock.domain.session.LessonStatus
import lt.ekdev.learnunlock.domain.session.SessionBuilder
import lt.ekdev.learnunlock.domain.session.SyncState
import lt.ekdev.learnunlock.domain.settings.Credentials
import lt.ekdev.learnunlock.domain.settings.SettingsField
import lt.ekdev.learnunlock.domain.sync.SyncErrorKind
import lt.ekdev.learnunlock.domain.sync.syncStatusLines
import lt.ekdev.learnunlock.text.Strings

/** Fake platform store; [failDecrypt] behaves like Android after a failed decryption. */
class FakeCredentialStore(
    var stored: Credentials? = null,
    private val failDecrypt: Boolean = false,
    private val failSave: Boolean = false,
    private val failLoad: Boolean = false,
) : CredentialStore {
    var clears = 0

    override suspend fun load(): Credentials? {
        if (failLoad) throw IllegalStateException("keystore unavailable")
        if (failDecrypt && stored != null) clear()
        return stored
    }

    override suspend fun save(credentials: Credentials) {
        if (failSave) throw CredentialStorageException()
        stored = credentials
    }

    override suspend fun clear() {
        clears++
        stored = null
    }
}

/**
 * A scripted backend on Ktor's MockEngine: records every request and answers from the
 * fields below; [statusFor] overrides the status of a path ("POST /reviews" gets the
 * POST answers instead), [networkError] makes a path throw.
 */
class FakeBackend {
    val requests = mutableListOf<HttpRequestData>()
    val bodies = mutableListOf<String>()

    var topics = listOf(TestJson.topic("t"))
    var lessons = listOf(TestJson.lesson("l"))
    var cards = listOf<String>()
    var session = TestJson.session()

    /** Answers `GET /reviews` given `since` (or null) and the request number (0-based). */
    var reviewPage: (since: String?, call: Int) -> List<String> = { _, _ -> emptyList() }
    private var reviewCalls = 0

    /** Answers POSTs in order; a null entry throws a network error. Default: 201 with the card's state. */
    val postAnswers = ArrayDeque<Pair<HttpStatusCode, String>?>()
    val statusFor = mutableMapOf<String, Pair<HttpStatusCode, String>>()

    /** When set, POSTs wait for it; [firstPost] completes when the first POST arrives. */
    var gate: CompletableDeferred<Unit>? = null
    val firstPost = CompletableDeferred<Unit>()

    val engine = MockEngine { request ->
        requests += request
        val body = request.body.toByteArray().decodeToString()
        bodies += body
        val path = request.url.encodedPath
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        if (request.method == HttpMethod.Post) {
            firstPost.complete(Unit)
            gate?.await()
            val answer = if (postAnswers.isEmpty()) {
                val sent = LearnJson.parseToJsonElement(body).jsonObject
                val id = sent["id"]!!.jsonPrimitive.content
                val cardId = sent["card_id"]!!.jsonPrimitive.content
                HttpStatusCode.Created to TestJson.reviewResult(id, cardId, reviewedAt = sent["reviewed_at"]!!.jsonPrimitive.content)
            } else {
                postAnswers.removeFirst() ?: throw RuntimeException("network down: ${request.url}")
            }
            return@MockEngine respond(answer.second, answer.first, json)
        }
        statusFor[path]?.let { return@MockEngine respond(it.second, it.first, json) }
        val text = when (path) {
            "/topics" -> "[" + topics.joinToString(",") + "]"
            "/lessons" -> "[" + lessons.joinToString(",") + "]"
            "/cards" -> "[" + cards.joinToString(",") + "]"
            "/reviews" -> "[" + reviewPage(request.url.parameters["since"], reviewCalls++).joinToString(",") + "]"
            "/session/today" -> session
            else -> return@MockEngine respond("""{"detail":"not found"}""", HttpStatusCode.NotFound, json)
        }
        respond(text, HttpStatusCode.OK, json)
    }

    fun gets(path: String? = null) = requests.filter { it.method == HttpMethod.Get && (path == null || it.url.encodedPath == path) }
    fun posts() = requests.filter { it.method == HttpMethod.Post }
    fun postIds() = bodies.filterIndexed { i, _ -> requests[i].method == HttpMethod.Post }
        .map { LearnJson.parseToJsonElement(it).jsonObject["id"]!!.jsonPrimitive.content }
}

/** FR-19: the sync engine against a MockEngine backend and the in-memory store. */
class SyncEngineTest {

    private val token = "Zq3_x-9KpL2mN8vR4tY6wB1cD5fG7hJ0kS2aE4uI6oP"
    private val url = "http://minipc.tail1234.ts.net:8000"
    private val created = "2026-11-01T10:00:00Z"
    private val now = Instant.parse("2026-12-01T07:30:00Z")
    private val vilnius = TimeZone.of("Europe/Vilnius")
    private val t0 = Instant.parse("2026-12-01T06:00:00Z")

    private val clock = object : Clock {
        override fun now(): Instant = this@SyncEngineTest.now
    }

    private class Setup(val store: LocalStore, val backend: FakeBackend, val creds: FakeCredentialStore, val engine: SyncEngine)

    private fun TestScope.setup(
        creds: FakeCredentialStore = FakeCredentialStore(Credentials(url, token)),
        pageSize: Int = 1000,
    ): Setup {
        val store = LocalStore(inMemoryDriver(), StandardTestDispatcher(testScheduler))
        val backend = FakeBackend()
        val engine = SyncEngine(store, LearnApi(backend.engine), creds, clock, vilnius, backgroundScope, pageSize)
        return Setup(store, backend, creds, engine)
    }

    private fun newFsrs() = FsrsCard(CardState.NEW, null, null, null, Instant.parse(created), null, 0, 0)

    private fun card(id: String, lessonId: String = "l", fsrs: FsrsCard = newFsrs()) =
        StoredCard(id, lessonId, "recall", "P $id", "A", null, null, fsrs, created, created)

    private suspend fun LocalStore.seed(vararg cards: StoredCard) = replaceContent(
        listOf(StoredTopic("t", "slug-t", "Topic t", "phase", 0, created, created)),
        listOf(StoredLesson("l", "t", "text", "Lesson l", null, null, null, null, null, LessonStatus.ACTIVE, 0, created, created)),
        cards.toList(),
        emptyList(),
        maxReviews = 20,
    )

    @Test
    fun fr19_queueIsSentInRecordedOrder() = runTest {
        val s = setup()
        s.store.seed(card("a"), card("b"))
        val r1 = s.store.recordReview("a", 3, t0, 4200)
        val r2 = s.store.recordReview("b", 2, t0 + 1.minutes, 5000)
        val r3 = s.store.recordReview("a", 4, t0 + 2.minutes, 3100)
        val recorded = s.store.queued()

        s.engine.sync(pull = false)

        assertEquals(listOf(r1, r2, r3), s.backend.postIds())
        s.backend.posts().forEach {
            assertEquals("$url/reviews", it.url.toString())
            assertEquals("Bearer $token", it.headers[HttpHeaders.Authorization])
        }
        s.backend.bodies.zip(recorded).forEach { (body, r) ->
            val json = LearnJson.parseToJsonElement(body).jsonObject
            assertEquals(r.id, json["id"]!!.jsonPrimitive.content)
            assertEquals(r.cardId, json["card_id"]!!.jsonPrimitive.content)
            assertEquals(r.rating.toString(), json["rating"]!!.jsonPrimitive.content)
            assertEquals(r.reviewedAt, Instant.parse(json["reviewed_at"]!!.jsonPrimitive.content))
            assertEquals(r.durationMs.toString(), json["duration_ms"]!!.jsonPrimitive.content)
        }
        assertEquals(emptyList(), s.store.queued())
    }

    @Test
    fun fr19_serverCardStateWins() = runTest {
        val s = setup()
        s.store.seed(card("a"))
        val r = s.store.recordReview("a", 3, t0, 4200)
        s.backend.postAnswers += HttpStatusCode.Created to
            TestJson.reviewResult(r, "a", stability = 9.99, due = "2026-12-05T06:00:00Z", reviewedAt = t0.toString())

        assertEquals(SyncResult.Success, s.engine.sync(pull = false))

        val a = assertNotNull(s.store.card("a")).fsrs
        assertEquals(9.99, a.stability)
        assertEquals(Instant.parse("2026-12-05T06:00:00Z"), a.due)
    }

    @Test
    fun fr19_pushOnlySyncMakesNoGetRequest() = runTest {
        val s = setup()
        s.store.seed(card("a"), card("b"))
        s.store.recordReview("a", 3, t0, 4200)
        s.store.recordReview("b", 3, t0, 4200)

        s.engine.sync(pull = false)

        assertEquals(2, s.backend.posts().size)
        assertEquals(emptyList(), s.backend.gets())
    }

    @Test
    fun fr19_stillQueuedReviewsAreReplayedOverTheServerState() = runTest {
        val s = setup()
        s.store.seed(card("a"))
        val r1 = s.store.recordReview("a", 3, t0, 4200)
        s.store.recordReview("a", 4, t0 + 20.minutes, 4200)
        s.backend.postAnswers += HttpStatusCode.Created to TestJson.reviewResult(r1, "a", stability = 9.99, reviewedAt = t0.toString())
        s.backend.postAnswers += null

        assertEquals(SyncResult.Offline, s.engine.sync())

        val r2 = s.store.queued().single()
        val server = FsrsCard(CardState.REVIEW, null, 9.99, 5.0, Instant.parse("2026-12-05T06:00:00Z"), t0, 1, 0)
        assertEquals(Fsrs.reviewCard(server, r2.rating, r2.reviewedAt), assertNotNull(s.store.card("a")).fsrs)
        assertEquals(emptyList(), s.backend.gets())
    }

    @Test
    fun fr19_aReplayAnsweredWith200DrainsTheQueue() = runTest {
        val s = setup()
        s.store.seed(card("a"))
        val r = s.store.recordReview("a", 3, t0, 4200)
        s.backend.postAnswers += HttpStatusCode.OK to TestJson.reviewResult(r, "a", stability = 7.5, reviewedAt = t0.toString())

        assertEquals(SyncResult.Success, s.engine.sync(pull = false))

        assertEquals(emptyList(), s.store.queued())
        assertEquals(SyncState.SYNCED, assertNotNull(s.store.review(r)).syncState)
        assertEquals(7.5, assertNotNull(s.store.card("a")).fsrs.stability)
    }

    @Test
    fun fr19_rejectedReviewsAreNotRetried() = runTest {
        val s = setup()
        s.store.seed(card("a"), card("b"))
        val r1 = s.store.recordReview("a", 3, t0, 4200)
        val r2 = s.store.recordReview("b", 3, t0, 4200)
        val r3 = s.store.recordReview("a", 3, t0 + 20.minutes, 4200)
        s.backend.cards = listOf(TestJson.card("a"), TestJson.card("b"))
        s.backend.postAnswers += HttpStatusCode.Conflict to """{"detail":{"code":"id_conflict"}}"""
        s.backend.postAnswers += HttpStatusCode.UnprocessableEntity to
            """{"detail":[{"type":"value_error","loc":["body","rating"],"msg":"bad"}]}"""
        s.backend.postAnswers += HttpStatusCode.Created to TestJson.reviewResult(r3, "a", reviewedAt = (t0 + 20.minutes).toString())
        var phase = 1
        s.backend.reviewPage = { _, _ ->
            if (phase == 1) {
                listOf(TestJson.reviewOut(r3, "a", reviewedAt = (t0 + 20.minutes).toString()))
            } else {
                listOf(
                    TestJson.reviewOut(r1, "a", createdAt = "2026-12-01T05:00:00Z", rating = 4),
                    TestJson.reviewOut(r3, "a", reviewedAt = (t0 + 20.minutes).toString()),
                )
            }
        }

        s.engine.sync(pull = false)

        assertEquals(listOf(r1, r2, r3), s.backend.postIds())
        assertEquals(0, s.store.status().queued)
        assertEquals(2, s.store.status().rejected)
        assertTrue(assertNotNull(s.store.review(r1)?.rejectReason).contains("409"))
        assertEquals(1, s.backend.gets("/cards").size, "a rejection pulls even on a push-only sync")

        phase = 2
        s.engine.sync()

        assertEquals(3, s.backend.posts().size)
        assertEquals(0, s.store.status().queued)
        assertEquals(1, s.store.status().rejected)
        assertEquals(SyncState.REJECTED, s.store.review(r2)?.syncState)
        val settled = assertNotNull(s.store.review(r1))
        assertEquals(SyncState.SYNCED, settled.syncState)
        assertEquals(4, settled.rating)
    }

    @Test
    fun fr19_transientFailuresKeepTheQueueInOrder() = runTest {
        val failures: List<Pair<HttpStatusCode, String>?> = listOf(
            HttpStatusCode.InternalServerError to """{"detail":"boom"}""",
            HttpStatusCode.TooManyRequests to "{}",
            HttpStatusCode.RequestTimeout to "{}",
            null,
        )
        for (failure in failures) {
            val s = setup()
            s.store.seed(card("a"), card("b"))
            val r1 = s.store.recordReview("a", 3, t0, 4200)
            val r2 = s.store.recordReview("b", 3, t0, 4200)
            s.backend.postAnswers += failure

            val result = s.engine.sync()

            assertFalse(result == SyncResult.Success, "$failure")
            assertEquals(listOf(r1), s.backend.postIds())
            assertEquals(emptyList(), s.backend.gets())
            assertEquals(listOf(r1, r2), s.store.queued().map { it.id })
            val firstBody = s.backend.bodies.single()

            s.backend.cards = listOf(TestJson.card("a"), TestJson.card("b"))
            assertEquals(SyncResult.Success, s.engine.sync())

            assertEquals(listOf(r1, r1, r2), s.backend.postIds())
            assertEquals(firstBody, s.backend.bodies[1])
            assertEquals(emptyList(), s.store.queued())
        }
    }

    @Test
    fun fr19_rejectedTokenStopsTheSync() = runTest {
        val s = setup()
        s.store.seed(card("a"))
        s.store.recordReview("a", 3, t0, 4200)
        val before = s.store.queued()
        s.backend.postAnswers += HttpStatusCode.Unauthorized to """{"detail":"unauthorized"}"""

        assertEquals(SyncResult.Unauthorized, s.engine.sync())

        assertEquals(1, s.backend.requests.size)
        assertEquals(before, s.store.queued())
        assertEquals(SyncErrorKind.UNAUTHORIZED, s.engine.status.value.lastError)
        assertTrue(Strings.syncErrorUnauthorized in syncStatusLines(s.engine.status.value, vilnius))

        val empty = setup()
        empty.backend.statusFor["/topics"] = HttpStatusCode.Unauthorized to """{"detail":"unauthorized"}"""

        assertEquals(SyncResult.Unauthorized, empty.engine.sync())

        assertEquals(1, empty.backend.requests.size)
    }

    @Test
    fun fr19_pullReplacesLocalContent() = runTest {
        val s = setup()
        s.store.seed(card("a"), card("x"))
        val due = (1..8).map { "d$it" }
        s.backend.topics = listOf(TestJson.topic("t", name = "Renamed"))
        // Lesson l (card a, never reviewed) is today's new lesson; l2's 8 review cards are due today.
        s.backend.lessons = listOf(TestJson.lesson("l"), TestJson.lesson("l2").replace("\"position\":0", "\"position\":1"))
        s.backend.cards = listOf(TestJson.card("a", stability = 3.3, due = "2026-12-10T06:00:00Z")) +
            due.map { TestJson.card(it, lessonId = "l2", due = "2026-12-01T05:00:00Z", lastReview = "2026-11-20T05:00:00Z") }
        s.backend.reviewPage = { _, _ ->
            listOf(
                TestJson.reviewOut("p1", "gone1", createdAt = "2026-11-20T05:00:01Z", reviewedAt = "2026-11-20T05:00:00Z"),
                TestJson.reviewOut("p2", "gone2", createdAt = "2026-11-21T05:00:01Z", reviewedAt = "2026-11-21T05:00:00Z"),
            )
        }
        s.backend.session = TestJson.session(dueTotal = 8, maxReviews = 5)

        assertEquals(SyncResult.Success, s.engine.sync())

        assertEquals("Renamed", s.store.topics().single().name)
        assertEquals(3.3, assertNotNull(s.store.card("a")).fsrs.stability)
        due.forEach { assertNotNull(s.store.card(it), it) }
        assertNull(s.store.card("x"))
        assertEquals(SyncState.SYNCED, s.store.review("p1")?.syncState)
        assertEquals(SyncState.SYNCED, s.store.review("p2")?.syncState)
        assertEquals(5, s.store.sessionMaxReviews())
        val session = SessionBuilder.build(s.store.snapshot(), now, vilnius, s.store.sessionMaxReviews())
        assertEquals(5, session.reviews.size)
        assertEquals(8, s.engine.status.value.serverReviewsDue)
        assertEquals(8, s.engine.status.value.phoneReviewsDue)
        assertEquals("Lesson l", s.engine.status.value.phoneNewLesson)
    }

    @Test
    fun fr19_unknownResponseFieldsAreIgnored() = runTest {
        val s = setup()
        s.backend.cards = listOf(TestJson.card("a").dropLast(1) + ""","future_field":1}""")

        assertEquals(SyncResult.Success, s.engine.sync())

        assertNotNull(s.store.card("a"))
    }

    @Test
    fun fr19_pullIsAllOrNothing() = runTest {
        val s = setup()
        s.store.seed(card("a"), card("x"))
        s.store.putMeta(SyncEngine.REVIEW_CURSOR_KEY, "2026-11-30T00:00:00Z")
        val snapshot = s.store.snapshot()
        val topics = s.store.topics()
        s.backend.topics = listOf(TestJson.topic("t", name = "Renamed"))
        s.backend.statusFor["/cards"] = HttpStatusCode.InternalServerError to "{}"

        assertEquals(SyncResult.ServerError, s.engine.sync())

        assertEquals(snapshot, s.store.snapshot())
        assertEquals(topics, s.store.topics())
        assertEquals("2026-11-30T00:00:00Z", s.store.metaValue(SyncEngine.REVIEW_CURSOR_KEY))
        assertEquals(SyncErrorKind.SERVER_ERROR.wire, s.store.metaValue(SyncEngine.LAST_SYNC_ERROR_KEY))
    }

    @Test
    fun fr19_reviewsArePulledWithACursor() = runTest {
        val s = setup(pageSize = 2)
        s.backend.cards = listOf(TestJson.card("a"))
        val c1 = "2026-12-01T06:00:01Z"
        val c2 = "2026-12-01T06:00:02Z"
        val c3 = "2026-12-01T06:00:03.5Z"
        // First sync: a full page, then one row; the second sync gets r3 again (stored once).
        s.backend.reviewPage = { _, call ->
            when (call) {
                0 -> listOf(TestJson.reviewOut("r1", "a", c1), TestJson.reviewOut("r2", "a", c2))
                1 -> listOf(TestJson.reviewOut("r3", "a", c3))
                else -> listOf(TestJson.reviewOut("r3", "a", c3))
            }
        }

        assertEquals(SyncResult.Success, s.engine.sync())
        assertEquals(SyncResult.Success, s.engine.sync())

        val pages = s.backend.gets("/reviews")
        assertEquals(3, pages.size)
        pages.forEach { assertEquals("2", it.url.parameters["limit"]) }
        assertNull(pages[0].url.parameters["since"])
        assertEquals(Instant.parse(c2), Instant.parse(assertNotNull(pages[1].url.parameters["since"])))
        assertEquals(Instant.parse(c3) - 5.minutes, Instant.parse(assertNotNull(pages[2].url.parameters["since"])))
        assertEquals(3, s.store.snapshot().reviews.size)
        assertEquals(listOf("r1", "r2", "r3"), s.store.snapshot().reviews.map { it.id }.sorted())
    }

    @Test
    fun fr19_stuckReviewCursor() = runTest {
        val s = setup(pageSize = 2)
        s.store.seed(card("a"))
        val snapshot = s.store.snapshot()
        val t = "2026-12-01T06:00:01Z"
        s.backend.cards = listOf(TestJson.card("a"), TestJson.card("b"))
        s.backend.reviewPage = { _, _ -> listOf(TestJson.reviewOut("r1", "a", t), TestJson.reviewOut("r2", "a", t)) }

        assertEquals(SyncResult.CursorStuck, s.engine.sync())

        val pages = s.backend.gets("/reviews")
        assertEquals(2, pages.size)
        assertEquals(Instant.parse(t), Instant.parse(assertNotNull(pages[1].url.parameters["since"])))
        assertEquals(snapshot, s.store.snapshot())
        assertEquals(emptyList(), s.backend.gets("/session/today"))
        assertEquals(SyncErrorKind.CURSOR_STUCK, s.engine.status.value.lastError)
    }

    @Test
    fun fr19_sessionRequestCarriesTheDeviceTimeZone() = runTest {
        val s = setup()
        s.backend.session = TestJson.session(dueTotal = 12)

        s.engine.sync()

        val request = s.backend.gets("/session/today").single()
        assertEquals("Europe/Vilnius", request.url.parameters["tz"])
        assertEquals(12, s.engine.status.value.serverReviewsDue)
    }

    @Test
    fun fr19_oneSyncAtATime() = runTest {
        val s = setup()
        s.store.seed(card("a"))
        val r = s.store.recordReview("a", 3, t0, 4200)
        s.backend.cards = listOf(TestJson.card("a"))
        val gate = CompletableDeferred<Unit>()
        s.backend.gate = gate

        val first = async { s.engine.sync() }
        val second = async { s.engine.sync() }
        s.backend.firstPost.await()
        testScheduler.advanceUntilIdle()
        gate.complete(Unit)
        first.await()
        second.await()

        assertEquals(listOf(r), s.backend.postIds())
    }

    @Test
    fun fr19_syncWithoutSettings() = runTest {
        val s = setup(creds = FakeCredentialStore(null))

        assertEquals(SyncResult.NotConfigured, s.engine.sync())

        assertEquals(emptyList(), s.backend.requests)
        assertFalse(s.engine.status.value.configured)
        assertEquals(Strings.syncNotConfigured, syncStatusLines(s.engine.status.value, vilnius).first())
    }

    @Test
    fun fr19_undecryptableToken() = runTest {
        val creds = FakeCredentialStore(Credentials(url, token), failDecrypt = true)
        val s = setup(creds = creds)

        assertEquals(SyncResult.NotConfigured, s.engine.sync())

        assertNull(creds.stored)
        assertEquals(emptyList(), s.backend.requests)
    }

    @Test
    fun fr19_emptyTokenFieldKeepsTheStoredToken() = runTest {
        val s = setup()

        assertEquals(SettingsResult.Saved, s.engine.saveSettings(url, ""))
        s.engine.sync()

        assertEquals("Bearer $token", s.backend.requests.first().headers[HttpHeaders.Authorization])

        val none = FakeCredentialStore(null)
        val empty = setup(creds = none)
        val result = empty.engine.saveSettings(url, "")

        assertEquals(SettingsResult.Invalid(mapOf(SettingsField.TOKEN to Strings.settingsTokenMissing)), result)
        assertNull(none.stored)
    }

    @Test
    fun fr19_failingLocalStoreGivesAnErrorStatusNotACrash() = runTest {
        val driver = inMemoryDriver()
        val store = LocalStore(driver, StandardTestDispatcher(testScheduler))
        driver.close()
        val backend = FakeBackend()
        val engine = SyncEngine(
            store, LearnApi(backend.engine), FakeCredentialStore(Credentials(url, token)), clock, vilnius, backgroundScope,
        )

        assertEquals(SyncResult.LocalError, engine.sync())
        engine.requestSync(pull = true)
        testScheduler.advanceUntilIdle()

        assertEquals(SyncErrorKind.LOCAL_ERROR, engine.status.value.lastError)
        assertFalse(engine.status.value.running)
        assertTrue(Strings.syncErrorLocal in syncStatusLines(engine.status.value, vilnius))
    }

    @Test
    fun fr19_failingCredentialStoreGivesAnErrorStatus() = runTest {
        val s = setup(creds = FakeCredentialStore(Credentials(url, token), failLoad = true))

        assertEquals(SyncResult.LocalError, s.engine.sync())

        assertEquals(emptyList(), s.backend.requests)
        assertEquals(SyncErrorKind.LOCAL_ERROR, s.engine.status.value.lastError)
        assertEquals(SettingsResult.Failed(Strings.settingsSaveFailed), s.engine.saveSettings(url, token))
    }

    @Test
    fun fr19_storageFailureOnSaveIsAFixedMessage() = runTest {
        val creds = FakeCredentialStore(null, failSave = true)
        val s = setup(creds = creds)

        val result = s.engine.saveSettings(url, token)

        assertEquals(SettingsResult.Failed(Strings.settingsSaveFailed), result)
        assertFalse(token in result.toString())
        assertNull(creds.stored)
    }

    @Test
    fun fr19_submitSettingsSavesInTheAppScope() = runTest {
        val creds = FakeCredentialStore(null)
        val s = setup(creds = creds)
        val result = CompletableDeferred<SettingsResult>()

        s.engine.submitSettings(url, token) { result.complete(it) }

        assertEquals(SettingsResult.Saved, result.await())
        assertEquals(Credentials(url, token), creds.stored)
        assertEquals(url, s.engine.storedUrl())
    }

    @Test
    fun fr19_savingNormalisesTheUrl() = runTest {
        val creds = FakeCredentialStore(null)
        val s = setup(creds = creds)

        assertEquals(SettingsResult.Saved, s.engine.saveSettings("http://MiniPC.Tail1234.TS.NET.:8000/", token))

        assertEquals(Credentials(url, token), creds.stored)
        assertTrue(s.engine.status.value.configured)
    }

    @Test
    fun fr19_changingTheBackendUrlResetsTheReviewCursor() = runTest {
        val s = setup()
        s.backend.cards = listOf(TestJson.card("a"))
        s.backend.reviewPage = { _, _ -> listOf(TestJson.reviewOut("r1", "a")) }
        s.engine.sync()
        assertNotNull(s.store.metaValue(SyncEngine.REVIEW_CURSOR_KEY))

        s.engine.saveSettings(url, "")
        s.engine.sync()
        s.engine.saveSettings("https://learn.example.org", "")
        s.engine.sync()

        val pages = s.backend.gets("/reviews")
        assertEquals(3, pages.size)
        assertNotNull(pages[1].url.parameters["since"])
        assertNull(pages[2].url.parameters["since"])
        assertEquals("learn.example.org", pages[2].url.host)
    }

    @Test
    fun fr19_tokenNeverAppearsInSyncText() = runTest {
        val answers: List<Pair<HttpStatusCode, String>?> = listOf(
            HttpStatusCode.Unauthorized to """{"detail":"unauthorized $token"}""",
            null,
            HttpStatusCode.InternalServerError to """{"detail":"$token"}""",
            HttpStatusCode.Conflict to """{"detail":{"code":"$token"}}""",
        )
        for (answer in answers) {
            val s = setup()
            s.store.seed(card("a"))
            s.store.recordReview("a", 3, t0, 4200)
            s.backend.postAnswers += answer
            s.backend.statusFor["/topics"] = HttpStatusCode.InternalServerError to """{"detail":"$token"}"""

            val result = s.engine.sync()

            assertFalse(token in result.toString())
            assertFalse(token in s.engine.status.value.toString())
            syncStatusLines(s.engine.status.value, vilnius).forEach { assertFalse(token in it) }
            assertFalse(token in (s.store.metaValue(SyncEngine.LAST_SYNC_ERROR_KEY) ?: ""))
            s.store.snapshot().reviews.forEach { assertFalse(token in (s.store.review(it.id)?.rejectReason ?: "")) }
        }
    }
}
