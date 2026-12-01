package lt.ekdev.learnunlock.domain.inbox

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import lt.ekdev.learnunlock.data.remote.ApiOutcome
import lt.ekdev.learnunlock.testing.StandardInbox
import lt.ekdev.learnunlock.testing.StandardInbox.D
import lt.ekdev.learnunlock.testing.StandardInbox.M
import lt.ekdev.learnunlock.testing.StandardInbox.P
import lt.ekdev.learnunlock.text.Strings

/** FR-22: the inbox state machine, pure. */
class InboxMachineTest {

    private val m = inboxEntry(StandardInbox.m)
    private val p = inboxEntry(StandardInbox.p)
    private val d = inboxEntry(StandardInbox.d)
    private val standard = listOf(m, p, d)

    private fun InboxState.on(event: InboxEvent): Pair<InboxState, List<InboxEffect>> = reduce(this, event)
    private fun InboxState.then(event: InboxEvent): InboxState = reduce(this, event).first

    private fun loaded(entries: List<InboxEntry> = standard): InboxState {
        val (s, effects) = InboxState().on(InboxEvent.Load)
        assertEquals(listOf<InboxEffect>(InboxEffect.Fetch(1)), effects)
        return s.then(InboxEvent.LoadResult(1, ApiOutcome.Ok(entries, 200)))
    }

    private val InboxState.ids: List<String> get() = assertIs<InboxPhase.Loaded>(phase).entries.map { it.id }
    private val InboxState.reading: String? get() = assertIs<InboxPhase.Loaded>(phase).readingId

    @Test
    fun fr22_actRemovesTheEntryAtOnceAndClosesItsReadingView() {
        val reading = loaded().then(InboxEvent.Open(P))
        assertEquals(P, reading.reading)

        val (s, effects) = reading.on(InboxEvent.Act(P, InboxAction.ARCHIVE))

        assertEquals(listOf(M, D), s.ids)
        assertNull(s.reading)
        assertEquals(listOf<InboxEffect>(InboxEffect.Send(P, InboxAction.ARCHIVE)), effects)
        assertEquals(setOf(P), s.pending.keys)
    }

    @Test
    fun fr22_actOnAnotherEntryKeepsTheReadingView() {
        val s = loaded().then(InboxEvent.Open(P)).then(InboxEvent.Act(M, InboxAction.ARCHIVE))
        assertEquals(P, s.reading)
    }

    @Test
    fun fr22_everyAnswerIsHandled() {
        val cases: List<Triple<ApiOutcome<Unit>, Boolean, String?>> = listOf(
            // outcome, entry stays gone, message
            Triple(ApiOutcome.Ok(Unit, 200), true, null),
            Triple(ApiOutcome.Rejected(409, "409"), true, Strings.inboxAlreadyHandled),
            Triple(ApiOutcome.Rejected(404, "404"), true, Strings.inboxAlreadyHandled),
            Triple(ApiOutcome.Unauthorized, false, Strings.inboxUnauthorized),
            Triple(ApiOutcome.Offline, false, Strings.inboxActionOffline),
            Triple(ApiOutcome.ServerError, false, Strings.inboxServerError),
            Triple(ApiOutcome.Rejected(422, "422 secret_reason"), false, Strings.inboxBadResponse),
            Triple(ApiOutcome.BadResponse, false, Strings.inboxBadResponse),
        )
        for ((outcome, gone, message) in cases) {
            val acted = loaded().then(InboxEvent.Act(P, InboxAction.APPROVE))
            val (s, effects) = acted.on(InboxEvent.ActResult(P, outcome))

            assertEquals(if (gone) listOf(M, D) else listOf(M, P, D), s.ids, "$outcome")
            assertEquals(message, s.message, "$outcome")
            assertTrue(s.pending.isEmpty())
            assertEquals(if (gone) listOf<InboxEffect>(InboxEffect.RequestSync) else emptyList(), effects, "$outcome")
            assertFalse(s.changedSinceSync)
            assertFalse(s.toString().contains("secret_reason"))
        }
    }

    @Test
    fun fr22_actionWithoutCredentialsPutsTheDraftBack() {
        val (s, effects) = loaded().then(InboxEvent.Act(P, InboxAction.APPROVE)).on(InboxEvent.ActNoCredentials(P))
        assertEquals(listOf(M, P, D), s.ids)
        assertEquals(Strings.inboxNotConfigured, s.message)
        assertEquals(emptyList(), effects)
    }

    @Test
    fun fr22_rollbackTakesItsServerPlaceAmongTheShownEntries() {
        val s = loaded()
            .then(InboxEvent.Act(P, InboxAction.APPROVE))
            .then(InboxEvent.Act(M, InboxAction.ARCHIVE))
            .then(InboxEvent.ActResult(P, ApiOutcome.ServerError))
        assertEquals(listOf(P, D), s.ids)
        val back = s.then(InboxEvent.ActResult(M, ApiOutcome.Offline))
        assertEquals(listOf(M, P, D), back.ids)
    }

    @Test
    fun fr22_oneSyncWhenThePendingSetDrainsWithAChange() {
        val two = loaded().then(InboxEvent.Act(P, InboxAction.APPROVE)).then(InboxEvent.Act(M, InboxAction.ARCHIVE))
        val (first, e1) = two.on(InboxEvent.ActResult(P, ApiOutcome.Ok(Unit, 200)))
        assertEquals(emptyList(), e1)
        assertTrue(first.changedSinceSync)
        val (second, e2) = first.on(InboxEvent.ActResult(M, ApiOutcome.Offline))
        assertEquals(listOf<InboxEffect>(InboxEffect.RequestSync), e2)
        assertFalse(second.changedSinceSync)
        assertEquals(listOf(M, D), second.ids)

        val (failed, e3) = loaded().then(InboxEvent.Act(P, InboxAction.APPROVE)).on(InboxEvent.ActResult(P, ApiOutcome.Offline))
        assertEquals(emptyList(), e3)
        assertFalse(failed.changedSinceSync)
    }

    @Test
    fun fr22_actIsIgnoredWhenItCannotApply() {
        val acted = loaded().then(InboxEvent.Act(P, InboxAction.APPROVE))
        assertEquals(acted to emptyList(), acted.on(InboxEvent.Act(P, InboxAction.APPROVE)))
        assertEquals(acted to emptyList(), acted.on(InboxEvent.Act(P, InboxAction.ARCHIVE)))
        val l = loaded()
        assertEquals(l to emptyList(), l.on(InboxEvent.Act("e0000000-0000-4000-8000-00000000ffff", InboxAction.ARCHIVE)))
        assertEquals(l to emptyList(), l.on(InboxEvent.Act(D, InboxAction.APPROVE)))
        val loading = InboxState().then(InboxEvent.Load)
        assertEquals(loading to emptyList(), loading.on(InboxEvent.Act(P, InboxAction.APPROVE)))
        val failed = loading.then(InboxEvent.LoadResult(1, ApiOutcome.Offline))
        assertEquals(failed to emptyList(), failed.on(InboxEvent.Act(P, InboxAction.APPROVE)))
    }

    @Test
    fun fr22_reloadHidesEntriesInFlight() {
        val acted = loaded().then(InboxEvent.Act(P, InboxAction.APPROVE))
        val (refreshing, effects) = acted.on(InboxEvent.Load)
        assertEquals(listOf<InboxEffect>(InboxEffect.Fetch(2)), effects)
        val reloaded = refreshing.then(InboxEvent.LoadResult(2, ApiOutcome.Ok(standard, 200)))
        assertEquals(listOf(M, D), reloaded.ids)
        assertEquals(listOf(M, P, D), reloaded.then(InboxEvent.ActResult(P, ApiOutcome.ServerError)).ids)
    }

    @Test
    fun fr22_aDraftFinishedDuringARefreshDoesNotComeBackFromTheOlderAnswer() {
        // The refresh's answer was built before the approve reached the server.
        val refreshing = loaded().then(InboxEvent.Load)
        val acted = refreshing.then(InboxEvent.Act(P, InboxAction.APPROVE))
        val done = acted.then(InboxEvent.ActResult(P, ApiOutcome.Ok(Unit, 200)))
        assertEquals(setOf(P), done.resolved)

        val reloaded = done.then(InboxEvent.LoadResult(2, ApiOutcome.Ok(standard, 200)))

        assertEquals(listOf(M, D), reloaded.ids)
        // The next load asks the server afresh, so the set is cleared.
        assertTrue(reloaded.then(InboxEvent.Load).resolved.isEmpty())
    }

    @Test
    fun fr22_aFailedActionDuringARefreshIsNotResolved() {
        val refreshing = loaded().then(InboxEvent.Load)
        val failed = refreshing.then(InboxEvent.Act(P, InboxAction.APPROVE)).then(InboxEvent.ActResult(P, ApiOutcome.ServerError))
        assertTrue(failed.resolved.isEmpty())
        assertEquals(listOf(M, P, D), failed.then(InboxEvent.LoadResult(2, ApiOutcome.Ok(standard, 200))).ids)
    }

    @Test
    fun fr22_anActionFinishedWithNoLoadInFlightIsNotRemembered() {
        val done = loaded().then(InboxEvent.Act(P, InboxAction.APPROVE)).then(InboxEvent.ActResult(P, ApiOutcome.Ok(Unit, 200)))
        assertTrue(done.resolved.isEmpty())
    }

    @Test
    fun fr22_rollbackWhileFailedLeavesThePhaseAlone() {
        val acted = loaded().then(InboxEvent.Act(P, InboxAction.APPROVE))
        // Not possible from Loaded (a failed refresh keeps the list), so force a failed phase.
        val failed = acted.copy(phase = InboxPhase.Failed(Strings.inboxOffline))
        val s = failed.then(InboxEvent.ActResult(P, ApiOutcome.ServerError))
        assertEquals(InboxPhase.Failed(Strings.inboxOffline), s.phase)
        assertTrue(s.pending.isEmpty())
        assertEquals(Strings.inboxServerError, s.message)
    }

    @Test
    fun fr22_reinsertIsIdempotent() {
        val acted = loaded().then(InboxEvent.Act(P, InboxAction.APPROVE))
        // A reload while the action was pending could not list P, but a forced state can.
        val withP = acted.copy(phase = InboxPhase.Loaded(standard, null))
        assertEquals(listOf(M, P, D), withP.then(InboxEvent.ActResult(P, ApiOutcome.Offline)).ids)
        // An answer for an id that is not pending changes nothing.
        val l = loaded()
        assertEquals(l to emptyList(), l.on(InboxEvent.ActResult(P, ApiOutcome.Offline)))
    }

    @Test
    fun fr22_refreshKeepsTheListAndAppliesOnlyTheLatestAnswer() {
        val l = loaded().then(InboxEvent.Open(P))
        val twice = l.then(InboxEvent.Load).then(InboxEvent.Load)
        val shown = assertIs<InboxPhase.Loaded>(twice.phase)
        assertTrue(shown.refreshing)
        assertEquals(listOf(M, P, D), twice.ids)
        assertEquals(3, twice.loadSeq)

        val latest = twice.then(InboxEvent.LoadResult(3, ApiOutcome.Ok(listOf(m), 200)))
        assertEquals(listOf(M), latest.ids)
        assertNull(latest.reading)
        assertFalse(assertIs<InboxPhase.Loaded>(latest.phase).refreshing)
        val stale = latest.then(InboxEvent.LoadResult(2, ApiOutcome.Ok(standard, 200)))
        assertEquals(latest, stale)
        assertEquals(latest, latest.then(InboxEvent.NoCredentials(2)))
    }

    @Test
    fun fr22_readingViewSurvivesARefreshThatStillListsIt() {
        val s = loaded().then(InboxEvent.Open(P)).then(InboxEvent.Load).then(InboxEvent.LoadResult(2, ApiOutcome.Ok(standard, 200)))
        assertEquals(P, s.reading)
        assertEquals(listOf(M, P, D), s.then(InboxEvent.Close).ids)
        assertNull(s.then(InboxEvent.Close).reading)
    }

    @Test
    fun fr22_failedRefreshKeepsTheEntries() {
        val s = loaded().then(InboxEvent.Load).then(InboxEvent.LoadResult(2, ApiOutcome.Offline))
        assertEquals(listOf(M, P, D), s.ids)
        assertFalse(assertIs<InboxPhase.Loaded>(s.phase).refreshing)
        assertEquals(Strings.inboxOffline, s.message)
        assertNull(s.then(InboxEvent.DismissMessage).message)

        val noCreds = loaded().then(InboxEvent.Load).then(InboxEvent.NoCredentials(2))
        assertEquals(listOf(M, P, D), noCreds.ids)
        assertEquals(Strings.inboxNotConfigured, noCreds.message)
    }

    @Test
    fun fr22_firstLoadFailures() {
        val loading = InboxState().then(InboxEvent.Load)
        assertEquals(InboxPhase.Loading, loading.phase)
        val cases = listOf(
            ApiOutcome.Offline to Strings.inboxOffline,
            ApiOutcome.Unauthorized to Strings.inboxUnauthorized,
            ApiOutcome.ServerError to Strings.inboxServerError,
            ApiOutcome.BadResponse to Strings.inboxBadResponse,
            ApiOutcome.Rejected(404, "404 secret_reason") to Strings.inboxBadResponse,
        )
        for ((outcome, message) in cases) {
            val s = loading.then(InboxEvent.LoadResult(1, outcome))
            assertEquals(InboxPhase.Failed(message), s.phase)
            assertFalse(s.toString().contains("secret_reason"))
        }
        assertEquals(InboxPhase.NotConfigured, loading.then(InboxEvent.NoCredentials(1)).phase)
        // Try again from a failed load goes back to Loading.
        val retry = loading.then(InboxEvent.LoadResult(1, ApiOutcome.Offline)).on(InboxEvent.Load)
        assertEquals(InboxPhase.Loading, retry.first.phase)
        assertEquals(listOf<InboxEffect>(InboxEffect.Fetch(2)), retry.second)
    }
}
