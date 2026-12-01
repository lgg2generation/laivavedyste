package lt.ekdev.learnunlock.inbox

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.settings.CredentialStore
import lt.ekdev.learnunlock.domain.inbox.InboxAction
import lt.ekdev.learnunlock.domain.inbox.InboxEffect
import lt.ekdev.learnunlock.domain.inbox.InboxEvent
import lt.ekdev.learnunlock.domain.inbox.InboxState
import lt.ekdev.learnunlock.domain.inbox.reduce
import lt.ekdev.learnunlock.domain.settings.Credentials

/**
 * Runs the inbox machine (FR-22, `add-inbox-screen` design §5) against [api] with the
 * stored [credentials], read per request. Effects run in [scope], the app's process scope,
 * so leaving the screen does not cancel a tap. Online-only: nothing is queued.
 * [requestSync] asks for one full sync; [countInbox] counts inbox lessons in the local store.
 */
class InboxController(
    private val api: LearnApi,
    private val credentials: CredentialStore,
    private val scope: CoroutineScope,
    private val requestSync: () -> Unit,
    private val countInbox: suspend () -> Int,
) {
    private val _state = MutableStateFlow(InboxState())
    val state: StateFlow<InboxState> = _state.asStateFlow()

    private val _count = MutableStateFlow(0)

    /** The home card's count: inbox lessons in the local store as of the last [refreshCount]. */
    val count: StateFlow<Int> = _count.asStateFlow()

    /** Applies [event] at once (an action hides its entry before any request) and runs its effects. */
    fun send(event: InboxEvent) {
        var effects: List<InboxEffect> = emptyList()
        _state.update { current ->
            val (next, out) = reduce(current, event)
            effects = out
            next
        }
        effects.forEach(::run)
    }

    /** Re-reads the home count; a failing store keeps the last count. */
    suspend fun refreshCount() {
        try {
            _count.value = countInbox()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Unit // no exception text is kept or shown
        }
    }

    private fun run(effect: InboxEffect) {
        when (effect) {
            is InboxEffect.Fetch -> scope.launch {
                val creds = loadCredentials()
                send(
                    if (creds == null) {
                        InboxEvent.NoCredentials(effect.loadSeq)
                    } else {
                        InboxEvent.LoadResult(effect.loadSeq, api.inbox(creds))
                    },
                )
            }
            is InboxEffect.Send -> scope.launch {
                val creds = loadCredentials()
                if (creds == null) {
                    send(InboxEvent.ActNoCredentials(effect.id))
                } else {
                    val outcome = when (effect.action) {
                        InboxAction.APPROVE -> api.approveInbox(creds, effect.id)
                        InboxAction.ARCHIVE -> api.archiveInbox(creds, effect.id)
                    }
                    send(InboxEvent.ActResult(effect.id, outcome))
                }
            }
            InboxEffect.RequestSync -> requestSync()
        }
    }

    /** The stored credentials, or null when none are stored or the store fails. */
    private suspend fun loadCredentials(): Credentials? = try {
        credentials.load()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
