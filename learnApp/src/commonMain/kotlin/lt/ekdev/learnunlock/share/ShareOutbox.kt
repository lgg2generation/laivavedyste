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
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.local.randomUuidV4
import lt.ekdev.learnunlock.data.remote.ApiOutcome
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.settings.CredentialStore
import lt.ekdev.learnunlock.domain.settings.Credentials
import lt.ekdev.learnunlock.domain.share.MAX_SHARES_PER_DAY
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

/** The meta values the outbox keeps (the local store's meta table; a seam for tests). */
interface ShareMeta {
    suspend fun metaValue(key: String): String?
    suspend fun putMeta(key: String, value: String)
    suspend fun removeMeta(key: String)
}

/** [LocalStore]'s meta table as [ShareMeta]. */
fun LocalStore.shareMeta(): ShareMeta {
    val store = this
    return object : ShareMeta {
        override suspend fun metaValue(key: String): String? = store.metaValue(key)
        override suspend fun putMeta(key: String, value: String) = store.putMeta(key, value)
        override suspend fun removeMeta(key: String) = store.removeMeta(key)
    }
}

/**
 * Shared links on their way to `POST /ingest` (FR-12, `add-share-intent` design §3). The
 * queue lives in meta [OUTBOX_KEY] (JSON, see [ShareQueue]); refused links are counted in
 * [REJECTED_KEY]; links accepted into the outbox per local day in [DAY_COUNT_PREFIX]`<date>`
 * (at most [MAX_SHARES_PER_DAY]). Sends run one at a time, in share order. Never stores or
 * logs exception text, response bodies or the token: [LearnApi] reduces every failure to an
 * [ApiOutcome] kind.
 */
class ShareOutbox(
    private val meta: ShareMeta,
    private val api: LearnApi,
    private val credentials: CredentialStore,
    private val clock: Clock,
    private val scope: CoroutineScope,
    private val zoneOf: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {
    constructor(
        store: LocalStore,
        api: LearnApi,
        credentials: CredentialStore,
        clock: Clock,
        scope: CoroutineScope,
        zoneOf: () -> TimeZone = { TimeZone.currentSystemDefault() },
    ) : this(store.shareMeta(), api, credentials, clock, scope, zoneOf)

    /** Held by [flush]: one send at a time; a second caller waits. Also guards [fates]. */
    private val sendLock = Mutex()

    /** Held around every read-modify-write of the stored queue and counters, and in [refreshCounts]. */
    private val queueLock = Mutex()

    /** What became of recently sent items, by id, for [submit]'s result. Last [FATES_KEPT] only; touched only under [sendLock]. */
    private val fates = LinkedHashMap<String, ShareResult>()

    private val _counts = MutableStateFlow(ShareCounts())
    val counts: StateFlow<ShareCounts> = _counts.asStateFlow()

    private sealed interface Enqueued {
        data class Queued(val id: String) : Enqueued
        data object Full : Enqueued
        data object DailyLimit : Enqueued
    }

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
            var enqueued = enqueue(item)
            if (enqueued == Enqueued.Full) {
                // Nothing stored yet; the caller need not wait for the send that may make room.
                notifyStored()
                flush()
                enqueued = enqueue(item)
            }
            notifyStored()
            val id = when (enqueued) {
                Enqueued.DailyLimit -> return ShareResult.DailyLimit
                Enqueued.Full -> return ShareResult.Full
                is Enqueued.Queued -> enqueued.id
            }
            val flushed = flush()
            sendLock.withLock { fates[id] }?.let { return it }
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

    /** [flush] for background callers: a failing local store gives null (nothing logged). Cancellation still propagates. */
    suspend fun flushQuietly(): FlushResult? = try {
        flush()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * Sends after every successful sync: each new, non-null `lastSyncAt` after the one seen
     * when following starts (that one is skipped; the start-up send is an explicit flush).
     * Subscribes before returning (undispatched), so a sync that ends right after this call
     * is not mistaken for the starting value.
     */
    fun followSyncs(status: StateFlow<SyncStatus>): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        status.map { it.lastSyncAt }.distinctUntilChanged().drop(1).collect { at ->
            if (at != null) flushQuietly()
        }
    }

    /** Reads the stored counts into [counts]; a failing store leaves them as they were. Never throws but on cancellation. */
    suspend fun refreshCounts() {
        try {
            queueLock.withLock {
                _counts.value = ShareCounts(readQueue().items.size, readRejected())
            }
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
                    // 201 with a readable body: newly queued. 200, or a 2xx body the app cannot
                    // read: the backend has it; removed either way so the head never blocks.
                    val fate = if (outcome.status == 201 && outcome.value != null) ShareResult.Sent else ShareResult.AlreadyQueued
                    remember(head.id, fate)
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

    /**
     * A URL already waiting gives that item (not counted again). Else the daily cap, then the
     * outbox size; else stored and counted for today's local date.
     */
    private suspend fun enqueue(item: QueuedShare): Enqueued = queueLock.withLock {
        val queue = readQueue()
        val waiting = queue.items.firstOrNull { it.url == item.url }
        if (waiting != null) return@withLock Enqueued.Queued(waiting.id)
        val day = clock.now().toLocalDateTime(zoneOf()).date.toString()
        val dayKey = DAY_COUNT_PREFIX + day
        val today = meta.metaValue(dayKey)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        if (today >= MAX_SHARES_PER_DAY) return@withLock Enqueued.DailyLimit
        val added = queue.add(item)
        if (added.outcome != ShareQueue.Add.Added) return@withLock Enqueued.Full
        meta.putMeta(OUTBOX_KEY, added.queue.encode())
        meta.putMeta(dayKey, (today + 1).toString())
        // One day's counter at a time: drop the last counted day's key when the day changes.
        val lastDay = meta.metaValue(DAY_KEY)
        if (lastDay != day) {
            if (lastDay != null) meta.removeMeta(DAY_COUNT_PREFIX + lastDay)
            meta.putMeta(DAY_KEY, day)
        }
        Enqueued.Queued(item.id)
    }.also { refreshCounts() }

    private suspend fun remove(id: String, refusedOne: Boolean) {
        queueLock.withLock {
            meta.putMeta(OUTBOX_KEY, readQueue().without(id).encode())
            if (refusedOne) meta.putMeta(REJECTED_KEY, (readRejected() + 1).toString())
        }
    }

    private suspend fun readQueue(): ShareQueue = ShareQueue.decode(meta.metaValue(OUTBOX_KEY))

    private suspend fun readRejected(): Int = meta.metaValue(REJECTED_KEY)?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    /** Called only from [send], under [sendLock]. */
    private fun remember(id: String, result: ShareResult) {
        fates[id] = result
        while (fates.size > FATES_KEPT) fates.remove(fates.keys.first())
    }

    companion object {
        const val OUTBOX_KEY = "share_outbox"
        const val REJECTED_KEY = "share_rejected"

        /** `share_day_count:<yyyy-mm-dd>` (local date): shares accepted into the outbox that day. */
        const val DAY_COUNT_PREFIX = "share_day_count:"

        /** The local date whose counter is kept, so the previous day's key can be removed. */
        const val DAY_KEY = "share_day"
        private const val FATES_KEPT = 100
    }
}
