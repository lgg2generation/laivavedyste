package lt.ekdev.learnunlock.domain.inbox

import lt.ekdev.learnunlock.data.remote.ApiOutcome
import lt.ekdev.learnunlock.text.Strings

/** What the inbox screen shows (FR-22, `add-inbox-screen` design §4). */
sealed interface InboxPhase {
    /** The first load. */
    data object Loading : InboxPhase

    data object NotConfigured : InboxPhase

    /** A first load failed: offline, 401, 429/5xx or bad response; [message] is a [Strings] entry. */
    data class Failed(val message: String) : InboxPhase

    /** [refreshing]: a reload is under way and the entries stay on screen. */
    data class Loaded(
        val entries: List<InboxEntry>,
        val readingId: String?,
        val refreshing: Boolean = false,
    ) : InboxPhase
}

/** An action in flight and the entry it hid, so a failure can put it back. */
data class Pending(val action: InboxAction, val entry: InboxEntry)

/**
 * The inbox's state. [pending] lives beside the phase, so a reload never loses an action in
 * flight; [message] is the last action's (or failed refresh's) [Strings] entry; [loadSeq]
 * names the latest load, older answers are dropped. [resolved] holds the ids whose action
 * changed the server while a load was in flight: that load's answer may predate the change,
 * so it must not bring them back. Cleared by the next [InboxEvent.Load].
 */
data class InboxState(
    val phase: InboxPhase = InboxPhase.Loading,
    val pending: Map<String, Pending> = emptyMap(),
    val message: String? = null,
    val changedSinceSync: Boolean = false,
    val loadSeq: Int = 0,
    val resolved: Set<String> = emptySet(),
)

sealed interface InboxEvent {
    /** Open, Refresh or Try again. */
    data object Load : InboxEvent
    data class LoadResult(val loadSeq: Int, val outcome: ApiOutcome<List<InboxEntry>>) : InboxEvent
    data class NoCredentials(val loadSeq: Int) : InboxEvent
    data class Open(val id: String) : InboxEvent
    data object Close : InboxEvent
    data class Act(val id: String, val action: InboxAction) : InboxEvent
    data class ActResult(val id: String, val outcome: ApiOutcome<Unit>) : InboxEvent

    /** No credentials (or a failing store) when the action was to be sent: no request was made. */
    data class ActNoCredentials(val id: String) : InboxEvent
    data object DismissMessage : InboxEvent
}

sealed interface InboxEffect {
    data class Fetch(val loadSeq: Int) : InboxEffect
    data class Send(val id: String, val action: InboxAction) : InboxEffect

    /** One full sync, so approved lessons reach the local deck (FR-19). */
    data object RequestSync : InboxEffect
}

/** The server's list order: newest `created_at` first, then `id` descending. */
private val serverOrder: Comparator<InboxEntry> =
    compareByDescending<InboxEntry> { it.createdAt }.thenByDescending { it.id }

/** The inbox's rules (design §3–§4), pure: the next state and the effects to run. */
fun reduce(state: InboxState, event: InboxEvent): Pair<InboxState, List<InboxEffect>> = when (event) {
    InboxEvent.Load -> {
        val seq = state.loadSeq + 1
        val phase = when (val p = state.phase) {
            is InboxPhase.Loaded -> p.copy(refreshing = true)
            else -> InboxPhase.Loading
        }
        // A new load clears the last message: the screen shows the fresh answer's state.
        state.copy(phase = phase, loadSeq = seq, message = null, resolved = emptySet()) to listOf(InboxEffect.Fetch(seq))
    }

    is InboxEvent.LoadResult -> if (event.loadSeq != state.loadSeq) state to emptyList() else loaded(state, event.outcome) to emptyList()

    is InboxEvent.NoCredentials -> if (event.loadSeq != state.loadSeq) {
        state to emptyList()
    } else {
        when (val p = state.phase) {
            is InboxPhase.Loaded -> state.copy(phase = p.copy(refreshing = false), message = Strings.inboxNotConfigured)
            else -> state.copy(phase = InboxPhase.NotConfigured)
        } to emptyList()
    }

    is InboxEvent.Open -> {
        val p = state.phase
        if (p is InboxPhase.Loaded && p.entries.any { it.id == event.id }) {
            state.copy(phase = p.copy(readingId = event.id)) to emptyList()
        } else {
            state to emptyList()
        }
    }

    InboxEvent.Close -> {
        val p = state.phase
        if (p is InboxPhase.Loaded) state.copy(phase = p.copy(readingId = null)) to emptyList() else state to emptyList()
    }

    is InboxEvent.Act -> act(state, event)

    is InboxEvent.ActResult -> {
        val outcome = event.outcome
        val handled = outcome is ApiOutcome.Rejected && (outcome.status == 409 || outcome.status == 404)
        when {
            // Success adds no message and deliberately keeps an earlier one (say, another
            // draft's failure), so a quick second tap does not hide why the first came back.
            outcome is ApiOutcome.Ok -> finish(state, event.id, changed = true, message = state.message)
            handled -> finish(state, event.id, changed = true, message = Strings.inboxAlreadyHandled)
            else -> finish(state, event.id, changed = false, message = actionMessage(outcome))
        }
    }

    is InboxEvent.ActNoCredentials -> finish(state, event.id, changed = false, message = Strings.inboxNotConfigured)

    InboxEvent.DismissMessage -> state.copy(message = null) to emptyList()
}

private fun loaded(state: InboxState, outcome: ApiOutcome<List<InboxEntry>>): InboxState {
    val current = state.phase
    if (outcome is ApiOutcome.Ok) {
        val entries = outcome.value.filter { it.id !in state.pending && it.id !in state.resolved }
        val reading = (current as? InboxPhase.Loaded)?.readingId?.takeIf { id -> entries.any { it.id == id } }
        return state.copy(phase = InboxPhase.Loaded(entries, reading, refreshing = false))
    }
    val message = loadMessage(outcome)
    return if (current is InboxPhase.Loaded) {
        state.copy(phase = current.copy(refreshing = false), message = message)
    } else {
        state.copy(phase = InboxPhase.Failed(message))
    }
}

private fun act(state: InboxState, event: InboxEvent.Act): Pair<InboxState, List<InboxEffect>> {
    val p = state.phase as? InboxPhase.Loaded ?: return state to emptyList()
    if (event.id in state.pending) return state to emptyList()
    val entry = p.entries.firstOrNull { it.id == event.id } ?: return state to emptyList()
    if (event.action !in inboxActions(entry)) return state to emptyList()
    val phase = p.copy(
        entries = p.entries.filter { it.id != event.id },
        readingId = p.readingId.takeIf { it != event.id },
    )
    return state.copy(phase = phase, pending = state.pending + (event.id to Pending(event.action, entry))) to
        listOf(InboxEffect.Send(event.id, event.action))
}

/** Ends the action on [id]: a failure puts the entry back in server order; a drained set with a change syncs once. */
private fun finish(state: InboxState, id: String, changed: Boolean, message: String?): Pair<InboxState, List<InboxEffect>> {
    val pending = state.pending[id] ?: return state to emptyList()
    var phase = state.phase
    if (!changed && phase is InboxPhase.Loaded && phase.entries.none { it.id == id }) {
        val entries = phase.entries
        val at = entries.indexOfFirst { serverOrder.compare(pending.entry, it) < 0 }.let { if (it < 0) entries.size else it }
        phase = phase.copy(entries = entries.subList(0, at) + pending.entry + entries.subList(at, entries.size))
    }
    val rest = state.pending - id
    val resolved = if (changed && isLoading(state.phase)) state.resolved + id else state.resolved
    val changedSinceSync = state.changedSinceSync || changed
    val sync = rest.isEmpty() && changedSinceSync
    val next = state.copy(
        phase = phase,
        pending = rest,
        message = message,
        changedSinceSync = changedSinceSync && !sync,
        resolved = resolved,
    )
    return next to if (sync) listOf(InboxEffect.RequestSync) else emptyList()
}

/** Whether a load is in flight: the first load, or a refresh of a loaded list. */
private fun isLoading(phase: InboxPhase): Boolean =
    phase is InboxPhase.Loading || (phase is InboxPhase.Loaded && phase.refreshing)

private fun loadMessage(outcome: ApiOutcome<*>): String = when (outcome) {
    ApiOutcome.Offline -> Strings.inboxOffline
    ApiOutcome.Unauthorized -> Strings.inboxUnauthorized
    ApiOutcome.ServerError -> Strings.inboxServerError
    else -> Strings.inboxBadResponse
}

private fun actionMessage(outcome: ApiOutcome<*>): String = when (outcome) {
    ApiOutcome.Offline -> Strings.inboxActionOffline
    ApiOutcome.Unauthorized -> Strings.inboxUnauthorized
    ApiOutcome.ServerError -> Strings.inboxServerError
    else -> Strings.inboxBadResponse
}
