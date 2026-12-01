package lt.ekdev.learnunlock.share

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.local.randomUuidV4
import lt.ekdev.learnunlock.data.remote.ApiOutcome
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.settings.CredentialStore
import lt.ekdev.learnunlock.domain.settings.Credentials
import lt.ekdev.learnunlock.domain.share.QueuedShare
import lt.ekdev.learnunlock.domain.share.SaveReason
import lt.ekdev.learnunlock.domain.share.ShareQueue
import lt.ekdev.learnunlock.domain.share.ShareResult
import lt.ekdev.learnunlock.domain.share.extractSharedUrl
import lt.ekdev.learnunlock.domain.share.shareNote
import lt.ekdev.learnunlock.domain.sync.SyncStatus

/** Links waiting and links the backend refused, for the sync card. */
data class ShareCounts(val pending: Int = 0, val rejected: Int = 0)

/**
 * One send of the outbox: how many went out ([sent]: 2xx) and were refused, and why it
 * stopped early (null: the outbox was emptied). Counts and kinds only, never text.
 */
data class FlushResult(val sent: Int, val refused: Int, val stoppedBy: SaveReason?)

/**
 * Shared links on their way to `POST /ingest` (FR-12, `add-share-intent` design §3). The
 * queue lives in meta [OUTBOX_KEY] (JSON, see [ShareQueue]); refused links are counted in
 * [REJECTED_KEY]. Sends run one at a time, in share order. Never stores or logs exception
 * text, response bodies or the token: [LearnApi] reduces every failure to an [ApiOutcome] kind.
 */
class ShareOutbox(
    private val store: LocalStore,
    private val api: LearnApi,
    private val credentials: CredentialStore,
    private val clock: Clock,
    private val scope: CoroutineScope,
) {
    /** Held by [flush]: one send at a time; a second caller waits. */
    private val sendLock = Mutex()

    /** Held around every read-modify-write of the stored queue and count. */
    private val queueLock = Mutex()

    /** What became of recently sent items, by id, for [submit]'s result. Last [FATES_KEPT] only. */
    private val fates = LinkedHashMap<String, ShareResult>()

    private val _counts = MutableStateFlow(ShareCounts())
    val counts: StateFlow<ShareCounts> = _counts.asStateFlow()

    /**
     * Takes the first web link from [text] (with [subject] as its note), stores it and tries
     * to send the outbox. [onStored] runs once, as soon as the share is stored (or at once
     * when there is nothing to store), even when this throws.
     */
    suspend fun submit(text: String?, subject: String?, onStored: () -> Unit = {}): ShareResult {
        var notified = false
        fun notifyStored() {
            if (!notified) {
                notified = true
                onStored()
            }
        }
        try {
            val url = extractSharedUrl(text)
            if (url == null) {
                notifyStored()
                return ShareResult.NoLink
            }
            val item = QueuedShare(
                id = randomUuidV4(),
                url = url,
                note = shareNote(subject, url),
                sharedAtMs = clock.now().toEpochMilliseconds(),
            )
            var add = enqueue(item)
            if (add.outcome == ShareQueue.Add.Full) {
                // Nothing stored yet; the caller need not wait for the send that may make room.
                notifyStored()
                flush()
                add = enqueue(item)
                if (add.outcome == ShareQueue.Add.Full) return ShareResult.Full
            }
            notifyStored()
            val id = when (add.outcome) {
                ShareQueue.Add.Duplicate -> add.queue.items.first { it.url == url }.id
                else -> item.id
            }
            val flushed = flush()
            fateOf(id)?.let { return it }
            return ShareResult.Saved(flushed.stoppedBy ?: SaveReason.OFFLINE)
        } finally {
            notifyStored()
        }
    }

    /**
     * Sends the waiting links in order: 2xx removes; a refusal (409, 422, other 4xx except
     * 401/408/429) removes and counts; anything else stops and keeps the rest. Without
     * stored settings nothing is sent.
     */
    suspend fun flush(): FlushResult = sendLock.withLock {
        try {
            val creds = loadCredentials() ?: return@withLock FlushResult(0, 0, SaveReason.NOT_CONFIGURED)
            send(creds)
        } finally {
            refreshCounts()
        }
    }

    /**
     * Sends after every successful sync: each new, non-null `lastSyncAt` after the one seen
     * when following starts (that one is skipped; the start-up send is an explicit [flush]).
     * Subscribes before returning (undispatched), so a sync that ends right after this call
     * is not mistaken for the starting value.
     */
    fun followSyncs(status: StateFlow<SyncStatus>): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        status.map { it.lastSyncAt }.distinctUntilChanged().drop(1).collect { at ->
            if (at != null) {
                try {
                    flush()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A failing local store: the next sync tries again. Nothing is logged.
                }
            }
        }
    }

    /** Reads the stored counts into [counts]; a failing store leaves them as they were. Never throws but on cancellation. */
    suspend fun refreshCounts() {
        try {
            _counts.value = ShareCounts(readQueue().items.size, readRejected())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nothing is logged; the next refresh tries again.
        }
    }

    private suspend fun send(creds: Credentials): FlushResult {
        var sent = 0
        var refused = 0
        while (true) {
            val head = queueLock.withLock { readQueue().items.firstOrNull() } ?: return FlushResult(sent, refused, null)
            when (val outcome = api.postIngest(creds, head.url, head.note)) {
                is ApiOutcome.Ok -> {
                    remove(head.id, refusedOne = false)
                    remember(head.id, if (outcome.value) ShareResult.Sent else ShareResult.AlreadyQueued)
                    sent++
                }
                is ApiOutcome.Rejected -> {
                    remove(head.id, refusedOne = true)
                    remember(head.id, ShareResult.Rejected)
                    refused++
                }
                ApiOutcome.Unauthorized -> return FlushResult(sent, refused, SaveReason.UNAUTHORIZED)
                ApiOutcome.Offline, ApiOutcome.ServerError, ApiOutcome.BadResponse ->
                    return FlushResult(sent, refused, SaveReason.OFFLINE)
            }
        }
    }

    private suspend fun loadCredentials(): Credentials? = try {
        credentials.load()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null // the platform store failed: treated as not set up, as the settings screen would show it
    }

    private suspend fun enqueue(item: QueuedShare): ShareQueue.AddResult = queueLock.withLock {
        val result = readQueue().add(item)
        if (result.outcome == ShareQueue.Add.Added) store.putMeta(OUTBOX_KEY, result.queue.encode())
        result
    }.also { refreshCounts() }

    private suspend fun remove(id: String, refusedOne: Boolean) {
        queueLock.withLock {
            store.putMeta(OUTBOX_KEY, readQueue().without(id).encode())
            if (refusedOne) store.putMeta(REJECTED_KEY, (readRejected() + 1).toString())
        }
    }

    private suspend fun readQueue(): ShareQueue = ShareQueue.decode(store.metaValue(OUTBOX_KEY))

    private suspend fun readRejected(): Int = store.metaValue(REJECTED_KEY)?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    private fun remember(id: String, result: ShareResult) {
        fates[id] = result
        while (fates.size > FATES_KEPT) fates.remove(fates.keys.first())
    }

    private fun fateOf(id: String): ShareResult? = fates[id]

    companion object {
        const val OUTBOX_KEY = "share_outbox"
        const val REJECTED_KEY = "share_rejected"
        private const val FATES_KEPT = 100
    }
}
