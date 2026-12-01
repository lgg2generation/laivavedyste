package lt.ekdev.learnunlock

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.assertIs
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import lt.ekdev.learnunlock.data.remote.LearnJson
import lt.ekdev.learnunlock.domain.session.CardStep
import lt.ekdev.learnunlock.domain.session.SessionState
import lt.ekdev.learnunlock.domain.settings.Credentials
import lt.ekdev.learnunlock.session.SessionAction
import lt.ekdev.learnunlock.session.SessionController
import lt.ekdev.learnunlock.testing.ExplainStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import lt.ekdev.learnunlock.blocker.FocusGate
import lt.ekdev.learnunlock.blocker.ProcessBootClock
import lt.ekdev.learnunlock.data.local.inMemoryDriver
import lt.ekdev.learnunlock.domain.blocker.GateState
import lt.ekdev.learnunlock.sync.FakeCredentialStore
import lt.ekdev.learnunlock.testing.SessionDriver
import lt.ekdev.learnunlock.testing.StandardStore
import lt.ekdev.learnunlock.testing.TestClock

/** FR-05: the app's wiring refreshes the gate after every recorded answer and every sync run. */
class AppDependenciesTest {

    private val clock = TestClock(Instant.parse("2026-12-01T06:00:00Z"))

    private object NoBlocker : FocusGate {
        override val supported = false
        override fun isEnabled() = false
        override fun openServiceSettings() {}
        override fun openAppInfo() {}
    }

    // The app's scope on the test scheduler, so advanceUntilIdle runs its work; cancelled by
    // each test (the sync-run listener never ends).
    private fun TestScope.appScope() = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())

    private fun TestScope.deps(scope: CoroutineScope): AppDependencies = AppDependencies.create(
        driver = inMemoryDriver(),
        credentials = FakeCredentialStore(), // not configured: a sync run ends at once, without HTTP
        httpEngine = MockEngine { respond("", HttpStatusCode.InternalServerError) },
        imageEngine = MockEngine { respond("", HttpStatusCode.NotFound) },
        dbDispatcher = StandardTestDispatcher(testScheduler),
        scope = scope,
        focusGate = NoBlocker,
        bootClock = ProcessBootClock(),
        clock = clock,
        zoneOf = { StandardStore.vilnius },
    )

    @Test
    fun fr05_aRecordedAnswerRefreshesTheGate() = runTest {
        val app = appScope()
        val deps = deps(app)
        deps.store.replaceContent(
            StandardStore.topics, StandardStore.lessons, StandardStore.cards, StandardStore.history, maxReviews = 20,
        )
        advanceUntilIdle()
        assertEquals(GateState.LOCKED_SESSION, deps.gate.status.value.state)

        SessionDriver(this, deps.store, clock, existing = deps.session).runToEnd()
        advanceUntilIdle()

        assertEquals(GateState.OPEN, deps.gate.status.value.state)
        assertEquals(1_200_000L, deps.gate.status.value.remainingMs)
        app.cancel()
    }

    @Test
    fun fr15_theAppsControllersAskTheBackendForGrades() = runTest {
        val app = appScope()
        val requests = mutableListOf<Pair<HttpRequestData, String>>()
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        // The backend on the test scheduler, so the grader's polling runs on virtual time.
        val backend = MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { request ->
                val path = request.url.encodedPath
                when {
                    request.method == HttpMethod.Post && path == "/grades" -> {
                        val body = request.body.toByteArray().decodeToString()
                        requests += request to body
                        val id = LearnJson.parseToJsonElement(body).jsonObject["review_id"]!!.jsonPrimitive.content
                        respond(grade(id, "pending"), HttpStatusCode.Accepted, json)
                    }
                    request.method == HttpMethod.Get && path.startsWith("/grades/") ->
                        respond(grade(path.removePrefix("/grades/"), "done"), HttpStatusCode.OK, json)
                    else -> respond("", HttpStatusCode.InternalServerError) // sync runs fail quietly
                }
            }
        }
        val deps = AppDependencies.create(
            driver = inMemoryDriver(),
            credentials = FakeCredentialStore(Credentials("http://pc.tail1234.ts.net:8000", "T")),
            httpEngine = MockEngine(backend),
            imageEngine = MockEngine { respond("", HttpStatusCode.NotFound) },
            dbDispatcher = StandardTestDispatcher(testScheduler),
            scope = app,
            focusGate = NoBlocker,
            bootClock = ProcessBootClock(),
            clock = clock,
            zoneOf = { StandardStore.vilnius },
        )
        ExplainStore.fill(deps.store)
        advanceUntilIdle()

        for ((name, controller) in listOf<Pair<String, SessionController>>("daily" to deps.session, "practice" to deps.practice, "redo" to deps.redo)) {
            requests.clear()
            controller.open()
            advanceUntilIdle()
            controller.send(SessionAction.Type("Retrieval"))
            controller.send(SessionAction.Check)
            advanceUntilIdle()

            val (request, body) = requests.single()
            assertEquals("http://pc.tail1234.ts.net:8000/grades", request.url.toString(), name)
            assertEquals("Bearer T", request.headers[HttpHeaders.Authorization], name)
            val sent = LearnJson.parseToJsonElement(body).jsonObject
            assertEquals(ExplainStore.E1, sent["card_id"]!!.jsonPrimitive.content, name)
            assertEquals("Retrieval", sent["answer_text"]!!.jsonPrimitive.content, name)
            val card = assertIs<SessionState.Card>(controller.state.value, name)
            val result = assertIs<CardStep.ExplainResult>(card.step, name)
            assertEquals(2, result.grade?.score, name)
        }
        app.cancel()
    }

    private fun grade(reviewId: String, status: String): String {
        val done = status == "done"
        return """{"review_id":"$reviewId","card_id":"${ExplainStore.E1}","status":"$status",""" +
            """"score":${if (done) 2 else null},"suggested_rating":${if (done) 3 else null},""" +
            """"missing_points":${if (done) "[\"generation\"]" else null},"feedback":${if (done) "\"Good.\"" else null},"error":null}"""
    }

    @Test
    fun fr05_aFinishedSyncRunRefreshesTheGate() = runTest {
        val app = appScope()
        val deps = deps(app)
        advanceUntilIdle()
        assertEquals(GateState.LOCKED_SESSION, deps.gate.status.value.state)

        // Written behind the gate's back; only a refresh can see it.
        deps.store.recordEmergencyUnlock(clock.now, clock.now + 5.minutes, "Instagram")
        advanceUntilIdle()
        assertEquals(GateState.LOCKED_SESSION, deps.gate.status.value.state)

        deps.engine.requestSync(pull = true)
        advanceUntilIdle()
        assertEquals(GateState.EMERGENCY, deps.gate.status.value.state)
        app.cancel()
    }
}
