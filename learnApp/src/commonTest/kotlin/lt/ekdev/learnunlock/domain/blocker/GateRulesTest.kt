package lt.ekdev.learnunlock.domain.blocker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.domain.session.ANSWER_MODE_CHOICE
import lt.ekdev.learnunlock.domain.session.ANSWER_MODE_SPOKEN
import lt.ekdev.learnunlock.domain.session.ANSWER_MODE_TYPED
import lt.ekdev.learnunlock.domain.session.SnapshotReview
import lt.ekdev.learnunlock.domain.session.SyncState

/**
 * FR-05 to FR-08 rules on [GateRules.evaluate]. Zone Europe/Vilnius (UTC+2 in December);
 * "today" is 2026-12-01. The *passed plan*: started 05:30Z with card a, complete at
 * 06:00Z, a typed answer of a at 05:59Z; the store holds a and an active lesson.
 */
class GateRulesTest {

    private val zone = TimeZone.of("Europe/Vilnius")
    private val today = LocalDate(2026, 12, 1)
    private fun t(iso: String) = Instant.parse(iso)
    private fun z(hhmm: String) = t("2026-12-01T$hhmm:00Z")

    private var seq = 0

    private fun typed(
        card: String,
        at: Instant,
        text: String? = "x",
        durationMs: Long = 5_000,
        state: SyncState = SyncState.QUEUED,
        rating: Int = 3,
    ) = SnapshotReview(
        id = "r${++seq}",
        cardId = card,
        reviewedAt = at,
        syncState = state,
        rating = rating,
        tooFast = durationMs < 3_000,
        answerMode = ANSWER_MODE_TYPED,
        hasAnswerText = !text.isNullOrBlank(),
    )

    private fun choice(card: String, at: Instant, durationMs: Long = 5_000) = SnapshotReview(
        id = "r${++seq}",
        cardId = card,
        reviewedAt = at,
        syncState = SyncState.QUEUED,
        rating = 3,
        tooFast = durationMs < 3_000,
        answerMode = ANSWER_MODE_CHOICE,
        hasAnswerText = true,
    )

    private fun session(
        cards: List<String>,
        date: LocalDate = today,
        startedAt: Instant = z("05:30"),
        completedAt: Instant? = z("06:00"),
        complete: Boolean = true,
        settled: Int = cards.size,
    ) = TodaySession(
        date = date,
        startedAt = startedAt,
        completedAt = completedAt,
        complete = complete,
        empty = cards.isEmpty(),
        settled = settled,
        total = cards.size,
        cardIds = cards,
    )

    private fun passedInput(
        extra: List<SnapshotReview> = emptyList(),
        held: Set<String> = setOf("a"),
        usage: DailyUsage? = null,
        emergencies: List<EmergencyUnlock> = emptyList(),
    ) = GateInput(
        session = session(listOf("a")),
        heldCardIds = held + extra.map { it.cardId },
        hasActiveContent = true,
        answers = listOf(typed("a", z("05:59"))) + extra,
        usage = usage,
        emergencies = emergencies,
    )

    private fun eval(input: GateInput, now: Instant = z("07:00")) = GateRules.evaluate(input, now, zone)

    private fun assertOpen(status: GateStatus, remainingMs: Long, halves: Int) {
        assertEquals(GateState.OPEN, status.state)
        assertEquals(remainingMs, status.remainingMs)
        assertEquals(halves, status.halvesTowardNext)
    }

    private fun emergency(start: Instant) = EmergencyUnlock("e-$start", start, start + EMERGENCY_DURATION, "Instagram")

    @Test
    fun fr05_lockedUntilTodaysSessionIsComplete() {
        val now = z("06:30")
        val none = eval(GateInput(null, setOf("a"), true, emptyList(), null, emptyList()), now)
        assertEquals(GateState.LOCKED_SESSION, none.state)
        assertEquals(0, none.settled)
        assertEquals(0, none.total)

        val cards = listOf("a", "b", "c", "d", "e")
        val partial = eval(
            GateInput(
                session(cards, completedAt = null, complete = false, settled = 3),
                cards.toSet(), true, emptyList(), null, emptyList(),
            ),
            now,
        )
        assertEquals(GateState.LOCKED_SESSION, partial.state)
        assertEquals(3, partial.settled)
        assertEquals(5, partial.total)

        val passed = eval(passedInput(), now)
        assertEquals(GateState.OPEN, passed.state)
        assertEquals(1_200_000L, passed.remainingMs)

        assertFalse(none.allowsBlocked)
        assertFalse(partial.allowsBlocked)
        assertTrue(passed.allowsBlocked)
    }

    @Test
    fun fr05_aPlanFromYesterdayDoesNotOpenToday() {
        val yesterday = session(
            listOf("a"),
            date = LocalDate(2026, 11, 30),
            startedAt = t("2026-11-30T05:30:00Z"),
            completedAt = t("2026-11-30T06:00:00Z"),
        )
        val status = eval(
            GateInput(yesterday, setOf("a"), true, listOf(typed("a", t("2026-11-30T05:59:00Z"))), null, emptyList()),
            z("06:00"),
        )
        assertEquals(GateState.LOCKED_SESSION, status.state)
        assertEquals(0, status.settled)
        assertEquals(0, status.total)
    }

    @Test
    fun fr05_midnightLocksAgain() {
        assertOpen(eval(passedInput(), t("2026-12-01T21:59:59Z")), 1_200_000L, 0)
        val after = eval(passedInput(), t("2026-12-01T22:00:00Z"))
        assertEquals(GateState.LOCKED_SESSION, after.state)
        assertEquals(0, after.settled)
        assertEquals(0, after.total)
    }

    @Test
    fun fr05_anEmptyStoreDoesNotOpenTheGate() {
        val empty = session(emptyList(), completedAt = null)
        val noContent = eval(GateInput(empty, emptySet(), false, emptyList(), null, emptyList()))
        assertEquals(GateState.LOCKED_NO_CONTENT, noContent.state)
        assertFalse(noContent.allowsBlocked)

        assertOpen(eval(GateInput(empty, emptySet(), true, emptyList(), null, emptyList())), 1_200_000L, 0)
    }

    @Test
    fun fr05_blankOrRushedAnswersKeepTheGateLocked() {
        val cards = listOf("a", "b", "c", "d", "e", "f")
        val answers = listOf(
            typed("a", z("05:50")),
            typed("b", z("05:51"), text = "  "),
            typed("c", z("05:52"), durationMs = 2_000),
            choice("d", z("05:53"), durationMs = 2_000),
            typed("e", z("05:54"), state = SyncState.REJECTED),
            choice("f", z("05:40")),
        )
        val input = GateInput(session(cards), cards.toSet(), true, answers, null, emptyList())

        val first = eval(input, z("06:30"))
        assertEquals(GateState.LOCKED_REDO, first.state)
        assertEquals(4, first.redoCount)
        assertFalse(first.allowsBlocked)

        val second = eval(input.copy(answers = answers + typed("b", z("06:10"))), z("06:30"))
        assertEquals(GateState.LOCKED_REDO, second.state)
        assertEquals(3, second.redoCount)
    }

    @Test
    fun fr05_aCardTheStoreNoLongerHoldsNeedsNoRealAnswer() {
        val input = GateInput(
            session = session(listOf("a", "g")),
            heldCardIds = setOf("a"),
            hasActiveContent = true,
            answers = listOf(typed("a", z("05:59")), typed("g", z("05:58"), text = "")),
            usage = null,
            emergencies = emptyList(),
        )
        assertOpen(eval(input), 1_200_000L, 0)
    }

    @Test
    fun fr06_fiveCountedCardsAddTwentyMinutes() {
        fun answered(n: Int) = (1..n).map { typed("t$it", z("06:10") + (it * 50).seconds) }
        assertOpen(eval(passedInput(answered(4))), 1_200_000L, 8)
        assertOpen(eval(passedInput(answered(5))), 2_400_000L, 0)
        assertOpen(eval(passedInput(answered(11))), 3_600_000L, 2)
    }

    @Test
    fun fr06_onlyAnswersAfterTheGateOpenedAndTodayCount() {
        val extra = listOf(typed("b1", z("05:59")), typed("b2", z("06:00"))) +
            (1..5).map { typed("y$it", t("2026-11-30T20:00:00Z")) } +
            (1..5).map { typed("j$it", z("06:30"), state = SyncState.REJECTED) } +
            (1..5).map { typed("f$it", t("2026-12-02T06:00:00Z")) }
        assertOpen(eval(passedInput(extra)), 1_200_000L, 0)
    }

    @Test
    fun fr06_redoAnswersDoNotCountTowardTopUps() {
        val cards = listOf("a", "b", "c", "d", "e")
        val blank = cards.mapIndexed { i, c -> typed(c, z("05:4$i"), text = null) }
        val redo = cards.mapIndexed { i, c -> typed(c, z("06:1$i")) }
        val input = GateInput(session(cards), cards.toSet(), true, blank + redo, null, emptyList())
        assertOpen(eval(input), 1_200_000L, 0)
    }

    @Test
    fun fr06_aCardCountsOnceADay() {
        val extra = listOf(
            typed("t1", z("06:10"), rating = 1),
            typed("t1", z("06:11"), rating = 1),
            typed("t1", z("06:12"), rating = 3),
            choice("t2", z("06:13")),
            typed("t2", z("06:14")),
        )
        assertOpen(eval(passedInput(extra)), 1_200_000L, 4)
    }

    @Test
    fun fr06_dailyUsageIsChargedAndClampedAtZero() {
        val usage = DailyUsage(today, 300_000)
        val status = eval(passedInput(usage = usage))
        assertOpen(status, 900_000L, 0)
        assertEquals(300_000L, status.usedMs)
        val out = eval(passedInput(usage = DailyUsage(today, 2_000_000)))
        assertEquals(GateState.OUT_OF_TIME, out.state)
        assertEquals(0L, out.remainingMs)
        assertFalse(out.allowsBlocked)
        // Yesterday's usage is not today's.
        assertOpen(eval(passedInput(usage = DailyUsage(LocalDate(2026, 11, 30), 2_000_000))), 1_200_000L, 0)
    }

    @Test
    fun fr06_dailyUsageAddsClampsAndStartsAgainAtMidnight() {
        val d1 = DailyUsage(today, 180_000)
        assertEquals(DailyUsage(LocalDate(2026, 12, 2), 10_000), DailyUsage.add(d1, 10_000, t("2026-12-01T22:00:30Z"), zone))
        assertEquals(DailyUsage(today, 240_000), DailyUsage.add(d1, 90_000, z("07:00"), zone))
        assertEquals(DailyUsage(today, 180_000), DailyUsage.add(d1, -5_000, z("07:00"), zone))
        assertEquals(DailyUsage(today, 5_000), DailyUsage.add(null, 5_000, z("07:00"), zone))
    }

    @Test
    fun fr06_dailyUsageRoundTripsAndRejectsGarbage() {
        val usage = DailyUsage(today, 180_000)
        assertEquals(usage, DailyUsage.decode(usage.encode()))
        assertNull(DailyUsage.decode(null))
        assertNull(DailyUsage.decode("not json"))
        assertNull(DailyUsage.decode("{\"date\":\"yesterday\",\"usedMs\":1}"))
        assertNull(DailyUsage.decode("{\"date\":\"2026-12-01\",\"usedMs\":-1}"))
        assertNull(DailyUsage.decode("{\"date\":\"2026-12-01\"}"))
    }

    @Test
    fun fr07_answersUnderThreeSecondsDoNotCount() {
        val fast = (1..5).map { typed("t$it", z("06:10"), durationMs = 2_999) }
        assertOpen(eval(passedInput(fast)), 1_200_000L, 0)
        val ok = (6..10).map { typed("t$it", z("06:11"), durationMs = 3_000) }
        assertOpen(eval(passedInput(fast + ok)), 2_400_000L, 0)
    }

    @Test
    fun fr07_multipleChoiceCountsHalf() {
        assertOpen(eval(passedInput((1..5).map { choice("c$it", z("06:10")) })), 1_200_000L, 5)
        assertOpen(eval(passedInput((1..10).map { choice("c$it", z("06:10")) })), 2_400_000L, 0)
        assertOpen(eval(passedInput((1..9).map { choice("c$it", z("06:10")) } + typed("c10", z("06:10")))), 2_400_000L, 1)
    }

    @Test
    fun fr07_aBlankRecallAnswerDoesNotCount() {
        val extra = (1..5).map { typed("t$it", z("06:10"), text = null) } +
            (6..10).map { typed("t$it", z("06:10"), text = "   ") } +
            (11..15).map { typed("t$it", z("06:10"), text = "x") }
        assertOpen(eval(passedInput(extra)), 2_400_000L, 0)
    }

    @Test
    fun fr15_explainAnswersCountLikeTypedOnes() {
        fun spoken(card: String, text: String?, durationMs: Long) =
            typed(card, z("06:10"), text = text, durationMs = durationMs).copy(answerMode = ANSWER_MODE_SPOKEN)
        val extra = (1..5).map { spoken("t$it", "x", 3_000) } +
            (6..10).map { spoken("t$it", "x", 2_999) } +
            (11..15).map { spoken("t$it", null, 5_000) }
        assertOpen(eval(passedInput(extra)), 2_400_000L, 0)
        assertEquals(2, GateRules.answerWeightHalves(spoken("a", "x", 3_000)))
    }

    @Test
    fun fr07_realAnswersAndWeights() {
        assertTrue(GateRules.isRealAnswer(typed("a", z("06:00"))))
        assertFalse(GateRules.isRealAnswer(typed("a", z("06:00"), text = " ")))
        assertFalse(GateRules.isRealAnswer(typed("a", z("06:00"), durationMs = 100)))
        assertTrue(GateRules.isRealAnswer(choice("a", z("06:00"))))
        assertEquals(0, GateRules.answerWeightHalves(typed("a", z("06:00"), text = null)))
        assertEquals(1, GateRules.answerWeightHalves(choice("a", z("06:00"))))
        assertEquals(2, GateRules.answerWeightHalves(typed("a", z("06:00"))))
    }

    @Test
    fun fr08_anEmergencyRunsForFiveMinutes() {
        val locked = GateInput(null, emptySet(), true, emptyList(), null, listOf(emergency(z("06:00"))))
        val during = eval(locked, t("2026-12-01T06:04:59Z"))
        assertEquals(GateState.EMERGENCY, during.state)
        assertTrue(during.allowsBlocked)
        assertEquals(2, during.emergenciesLeft)
        assertEquals(z("06:05"), during.emergencyUntil)
        val after = eval(locked, z("06:05"))
        assertEquals(GateState.LOCKED_SESSION, after.state)
        assertNull(after.emergencyUntil)
    }

    @Test
    fun fr08_threeInSevenDays() {
        val log = listOf(
            emergency(t("2026-11-30T06:00:00Z")),
            emergency(t("2026-12-01T06:00:00Z")),
            emergency(t("2026-12-02T06:00:00Z")),
        )
        val locked = GateInput(null, emptySet(), true, emptyList(), null, log)
        val full = eval(locked, t("2026-12-03T06:00:00Z"))
        assertEquals(GateState.LOCKED_SESSION, full.state)
        assertEquals(0, full.emergenciesLeft)
        assertEquals(t("2026-12-07T06:00:00Z"), full.nextEmergencyAt)
        assertFalse(GateRules.canStartEmergency(full))

        val later = eval(locked, t("2026-12-07T06:00:00Z"))
        assertEquals(1, later.emergenciesLeft)
        assertNull(later.nextEmergencyAt)
        assertTrue(GateRules.canStartEmergency(later))
    }

    @Test
    fun fr08_aClockMovedBackDoesNotGiveUnlocksBack() {
        val log = listOf(
            emergency(t("2026-12-10T06:00:00Z")),
            emergency(t("2026-12-10T07:00:00Z")),
            emergency(t("2026-12-10T08:00:00Z")),
        )
        val status = eval(GateInput(null, emptySet(), true, emptyList(), null, log), z("06:00"))
        assertEquals(GateState.LOCKED_SESSION, status.state)
        assertEquals(0, status.emergenciesLeft)
        assertNotNull(status.nextEmergencyAt)
        assertFalse(GateRules.canStartEmergency(status))
    }

    @Test
    fun fr08_notWhileOpenOrDuringAnotherEmergency() {
        assertFalse(GateRules.canStartEmergency(eval(passedInput())))
        val running = eval(
            GateInput(null, emptySet(), true, emptyList(), null, listOf(emergency(z("06:00")))),
            z("06:02"),
        )
        assertFalse(GateRules.canStartEmergency(running))
    }

    @Test
    fun fr06_formatMinutes() {
        assertEquals("4:05", formatMinutes(245_000))
        assertEquals("0:00", formatMinutes(-1))
        assertEquals("20:00", formatMinutes(1_200_000))
    }

    @Test
    fun fr06_planCardsAnsweredAgainDoNotCountTowardTopUps() {
        val cards = listOf("a", "b", "c", "d", "e")
        val first = cards.mapIndexed { i, c -> typed(c, z("05:4$i")) }
        val again = cards.mapIndexed { i, c -> typed(c, z("06:1$i")) }
        val input = GateInput(session(cards), cards.toSet(), true, first + again, null, emptyList())
        assertOpen(eval(input), 1_200_000L, 0)
    }
}
