package lt.ekdev.learnunlock.domain.fsrs

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import lt.ekdev.learnunlock.fixtures.FSRS_CASES_JSON
import kotlinx.serialization.json.Json

/**
 * The Kotlin port reproduces `backend/tests/fixtures/fsrs_cases.json`, read through
 * `FSRS_CASES_JSON`, which Gradle's `generateFsrsFixture` builds from that file (FR-10).
 */
class FsrsFixtureTest {

    private val fixture: JsonObject = Json.parseToJsonElement(FSRS_CASES_JSON).jsonObject
    private val cases: List<JsonObject> = fixture.getValue("cases").jsonArray.map { it.jsonObject }

    private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content
    private fun JsonObject.optInt(key: String): Int? = (get(key) as? JsonPrimitive)?.intOrNull
    private fun JsonObject.optDouble(key: String): Double? = (get(key) as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.optInstant(key: String): Instant? =
        get(key).takeUnless { it == null || it is JsonNull }?.let { Instant.parse(it.jsonPrimitive.content) }

    private fun card(json: JsonObject) = FsrsCard(
        state = CardState.fromWire(json.str("state")),
        step = json.optInt("step"),
        stability = json.optDouble("stability"),
        difficulty = json.optDouble("difficulty"),
        due = Instant.parse(json.str("due")),
        lastReview = json.optInstant("last_review"),
        reps = json.getValue("reps").jsonPrimitive.int,
        lapses = json.getValue("lapses").jsonPrimitive.int,
    )

    @Test
    fun fr10_appMatchesTheSharedFsrsFixture() {
        assertTrue(cases.isNotEmpty(), "fixture has no cases")
        for (case in cases) {
            val name = case.str("name")
            val input = card(case.getValue("card").jsonObject)
            val expected = card(case.getValue("expected").jsonObject)

            val result = Fsrs.reviewCard(
                input,
                case.getValue("rating").jsonPrimitive.int,
                Instant.parse(case.str("reviewed_at")),
            )

            assertEquals(expected.state, result.state, "$name: state")
            assertEquals(expected.step, result.step, "$name: step")
            assertEquals(expected.due, result.due, "$name: due")
            assertEquals(expected.lastReview, result.lastReview, "$name: last_review")
            assertEquals(expected.reps, result.reps, "$name: reps")
            assertEquals(expected.lapses, result.lapses, "$name: lapses")
            assertClose(expected.stability, result.stability, "$name: stability")
            assertClose(expected.difficulty, result.difficulty, "$name: difficulty")
        }
    }

    @Test
    fun fr10_fixtureSettingsEqualThePort() {
        assertEquals(Fsrs.REFERENCE_VERSION, fixture.str("fsrs_version"))
        assertEquals("6.3.4", Fsrs.REFERENCE_VERSION)
        assertEquals(Fsrs.PARAMETERS, fixture.getValue("parameters").jsonArray.map { it.jsonPrimitive.double })
        assertEquals(Fsrs.DESIRED_RETENTION, fixture.getValue("desired_retention").jsonPrimitive.double)
        assertEquals(
            Fsrs.LEARNING_STEPS.map { it.inWholeSeconds },
            (fixture.getValue("learning_steps_s") as JsonArray).map { it.jsonPrimitive.long },
        )
        assertEquals(
            Fsrs.RELEARNING_STEPS.map { it.inWholeSeconds },
            (fixture.getValue("relearning_steps_s") as JsonArray).map { it.jsonPrimitive.long },
        )
        assertEquals(Fsrs.MAXIMUM_INTERVAL_DAYS, fixture.getValue("maximum_interval_days").jsonPrimitive.int)
    }

    @Test
    fun fr10_fixtureCoversEveryKind() {
        val required = buildList {
            for (state in listOf("new", "learning", "review", "relearning")) {
                for (rating in 1..4) add("$state rating-$rating")
            }
            addAll(listOf("short-term", "long-term", "early", "overdue-100d", "max-interval", "step-guard", "half-even"))
        }
        val present = mutableSetOf<String>()
        for (case in cases) {
            val kinds = case.getValue("kinds").jsonArray.map { it.jsonPrimitive.content }
            val state = case.getValue("card").jsonObject.str("state")
            present += kinds
            present += kinds.filter { it.startsWith("rating") }.map { "$state $it" }
        }
        val missing = required.filterNot { it in present }
        if (missing.isNotEmpty()) fail("fixture lacks cases of kind: $missing")
    }

    private fun assertClose(expected: Double?, actual: Double?, what: String) {
        if (expected == null || actual == null) {
            assertEquals(expected, actual, what)
        } else {
            assertTrue(abs(expected - actual) <= 1e-9, "$what: expected $expected, was $actual")
        }
    }
}
