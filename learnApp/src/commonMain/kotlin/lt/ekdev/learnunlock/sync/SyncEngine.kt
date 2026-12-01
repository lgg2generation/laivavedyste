package lt.ekdev.learnunlock.sync

import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import lt.ekdev.learnunlock.data.local.LocalStore
import lt.ekdev.learnunlock.data.local.ServerReview
import lt.ekdev.learnunlock.data.remote.ApiOutcome
import lt.ekdev.learnunlock.data.remote.LearnApi
import lt.ekdev.learnunlock.data.settings.CredentialStore
import lt.ekdev.learnunlock.domain.session.SessionBuilder
import lt.ekdev.learnunlock.domain.settings.BackendSettings
import lt.ekdev.learnunlock.domain.settings.Credentials
import lt.ekdev.learnunlock.domain.settings.SettingsField
import lt.ekdev.learnunlock.domain.sync.SyncErrorKind
import lt.ekdev.learnunlock.domain.sync.SyncStatus
import lt.ekdev.learnunlock.text.Strings

/** How a sync ended. Names only: no exception text, URL or token. */
sealed interface SyncResult {
    data object Success : SyncResult
    data object NotConfigured : SyncResult
    data object Unauthorized : SyncResult
    data object Offline : SyncResult
    data object ServerError : SyncResult
    data object CursorStuck : SyncResult
    data object BadResponse : SyncResult

    /** The local store or credential storage threw; no exception text is kept. */
    data object LocalError : SyncResult
}

sealed interface SettingsResult {
    data object Saved : SettingsResult

    /** Messages from [Strings] per field; nothing was stored. */
    data class Invalid(val errors: Map<SettingsField, String>) : SettingsResult

    /** Storing failed on the phone; [message] is a fixed [Strings] entry. */
    data class Failed(val message: String) : SettingsResult
}

/**
 * Syncs the local store with the backend (FR-19, `add-app-sync` design §2–§3).
 *
 * A sync first sends the queued reviews one by one in recorded order (server wins, then
 * the card's still-queued reviews are replayed), then, for a full sync or after any
 * rejection, pulls topics, lessons, cards, reviews (paged by a `created_at` cursor) and
 * today's server session, and replaces the local content in one transaction only when
 * every request succeeded. Syncs run one at a time.
 */
class SyncEngine(
    private val store: LocalStore,
    private val api: LearnApi,
    private val credentials: CredentialStore,
    private val clock: Clock,
    private val zone: TimeZone,
    private val scope: CoroutineScope,
    private val reviewPageSize: Int = DEFAULT_REVIEW_PAGE_SIZE,
) {
    init {
        require(reviewPageSize in 1..DEFAULT_REVIEW_PAGE_SIZE) { "reviewPageSize must be 1..1000" }
    }

    private val mutex = Mutex()
    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _runsFinished = MutableStateFlow(0L)

    /** Counts finished sync runs (success or not), so a listener sees every run end even when `running` flips too fast to observe (the daily gate refreshes on it, FR-05). */
    val runsFinished: StateFlow<Long> = _runsFinished.asStateFlow()

    /** Once per process at app start: status from the store, then a full sync. */
    fun start() {
        scope.launch {
            refreshStatus()
            sync(pull = true)
        }
    }

    /** Runs [sync] in the injected scope (the app's). */
    fun requestSync(pull: Boolean) {
        scope.launch { sync(pull) }
    }

    /**
     * One sync; waits for a running one first. With [pull] false it makes no GET request
     * unless a review was rejected. Never throws except on cancellation: a failing store
     * ends as [SyncResult.LocalError].
     */
    suspend fun sync(pull: Boolean = true): SyncResult = mutex.withLock {
        _status.update { it.copy(running = true) }
        var result = try {
            runSync(pull)
        } catch (e: CancellationException) {
            _status.update { it.copy(running = false) }
            throw e
        } catch (e: Exception) {
            SyncResult.LocalError
        }
        _status.update { it.copy(running = false) }
        try {
            record(result)
            refreshStatusLocked()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            result = SyncResult.LocalError
            _status.update { it.copy(lastError = SyncErrorKind.LOCAL_ERROR) }
        }
        _runsFinished.update { it + 1 }
        result
    }

    /**
     * [saveSettings] in the app scope (so leaving the screen does not cancel it), then a
     * full sync after [SettingsResult.Saved]; [onResult] gets the outcome.
     */
    fun submitSettings(url: String, tokenInput: String, onResult: (SettingsResult) -> Unit) {
        scope.launch {
            val result = saveSettings(url, tokenInput)
            onResult(result)
            if (result == SettingsResult.Saved) sync(pull = true)
        }
    }

    /** The stored backend URL (never the token), or null. */
    suspend fun storedUrl(): String? = try {
        credentials.load()?.url
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * Validates and stores the settings. An empty [tokenInput] keeps the stored token;
     * a URL different from the stored one clears the review cursor. Does not sync: the
     * caller requests one after [SettingsResult.Saved].
     */
    suspend fun saveSettings(url: String, tokenInput: String): SettingsResult = mutex.withLock {
        try {
            saveSettingsLocked(url, tokenInput)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { // CredentialStorageException or a failing store: no text kept
            SettingsResult.Failed(Strings.settingsSaveFailed)
        }
    }

    private suspend fun saveSettingsLocked(url: String, tokenInput: String): SettingsResult {
        val stored = credentials.load()
        val token = tokenInput.ifEmpty { stored?.token }
        if (token == null) {
            val errors = mutableMapOf(SettingsField.TOKEN to Strings.settingsTokenMissing)
            if (BackendSettings.normalizeUrl(url) == null) errors[SettingsField.URL] = Strings.settingsUrlInvalid
            return SettingsResult.Invalid(errors)
        }
        val checked = BackendSettings.validate(url, token)
        val normalized = checked.normalizedUrl
        if (!checked.isValid || normalized == null) return SettingsResult.Invalid(checked.errors)
        if (stored?.url != normalized) store.removeMeta(REVIEW_CURSOR_KEY)
        credentials.save(Credentials(normalized, token))
        refreshStatusLocked()
        return SettingsResult.Saved
    }

    /** Re-reads the store and credentials into [status] (e.g. at app start). */
    suspend fun refreshStatus() {
        mutex.withLock {
            try {
                refreshStatusLocked()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _status.update { it.copy(lastError = SyncErrorKind.LOCAL_ERROR) }
            }
        }
    }

    private suspend fun runSync(pull: Boolean): SyncResult {
        val creds = credentials.load() ?: return SyncResult.NotConfigured
        var rejectedAny = false
        for (review in store.queued()) {
            when (val outcome = api.postReview(creds, review)) {
                is ApiOutcome.Ok -> store.applyAccepted(outcome.value.review, outcome.value.card)
                is ApiOutcome.Rejected -> {
                    store.markRejected(review.id, outcome.reason.replace(creds.token, "***"))
                    rejectedAny = true
                }
                else -> return outcome.failure()
            }
        }
        // After a rejection the pull runs even for a push-only sync, so a rejected review's
        // local effect on its card does not last (add-app-store review decision).
        if (!pull && !rejectedAny) return SyncResult.Success
        return pullAll(creds)
    }

    private suspend fun pullAll(creds: Credentials): SyncResult {
        val topics = api.topics(creds).okOr { return it }
        val lessons = api.lessons(creds).okOr { return it }
        val cards = api.cards(creds).okOr { return it }

        val oldCursor = store.metaValue(REVIEW_CURSOR_KEY)?.let { parseInstant(it) }
        val rows = LinkedHashMap<String, ServerReview>()
        var newest: Instant? = null
        var since = oldCursor
        while (true) {
            val page = api.reviews(creds, since, reviewPageSize).okOr { return it }
            val times = page.map { parseInstant(it.createdAt) ?: return SyncResult.BadResponse }
            page.forEach { rows[it.id] = it }
            times.maxOrNull()?.let { t -> if (newest.let { it == null || t > it }) newest = t }
            if (page.size < reviewPageSize) break
            val last = times.last()
            if (since != null && last <= since) return SyncResult.CursorStuck
            since = last
        }

        val session = api.sessionToday(creds, zone.id).okOr { return it }

        val meta = buildMap {
            newest?.let { put(REVIEW_CURSOR_KEY, (it - CURSOR_OVERLAP).toString()) }
            put(SERVER_REVIEWS_DUE_KEY, session.reviewsDueTotal.toString())
        }
        return try {
            store.replaceContent(topics, lessons, cards, rows.values.toList(), session.maxReviews, meta)
            SyncResult.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SyncResult.BadResponse // repeated ids or the like in the pulled content; store unchanged
        }
    }

    private suspend fun record(result: SyncResult) {
        when (result) {
            SyncResult.Success -> {
                store.putMeta(LAST_SYNC_AT_KEY, clock.now().toString())
                store.removeMeta(LAST_SYNC_ERROR_KEY)
            }
            SyncResult.NotConfigured -> Unit
            else -> result.errorKind()?.let { store.putMeta(LAST_SYNC_ERROR_KEY, it.wire) }
        }
    }

    private suspend fun refreshStatusLocked() {
        val counts = store.status()
        val session = SessionBuilder.build(store.snapshot(), clock.now(), zone, store.sessionMaxReviews())
        val running = _status.value.running
        _status.value = SyncStatus(
            configured = credentials.load() != null,
            running = running,
            lastSyncAt = store.metaValue(LAST_SYNC_AT_KEY)?.let { parseInstant(it) },
            lastError = SyncErrorKind.fromWire(store.metaValue(LAST_SYNC_ERROR_KEY)),
            queued = counts.queued,
            rejected = counts.rejected,
            phoneReviewsDue = session.reviewsDueTotal,
            phoneNewLesson = session.newLesson?.let { store.lessonTitle(it.lessonId) },
            serverReviewsDue = store.metaValue(SERVER_REVIEWS_DUE_KEY)?.toIntOrNull(),
        )
    }

    private inline fun <T> ApiOutcome<T>.okOr(fail: (SyncResult) -> Nothing): T = when (this) {
        is ApiOutcome.Ok -> value
        else -> fail(failure())
    }

    private fun ApiOutcome<*>.failure(): SyncResult = when (this) {
        is ApiOutcome.Ok -> SyncResult.Success
        is ApiOutcome.Rejected, ApiOutcome.BadResponse -> SyncResult.BadResponse // a GET refused: unexpected
        ApiOutcome.Unauthorized -> SyncResult.Unauthorized
        ApiOutcome.Offline -> SyncResult.Offline
        ApiOutcome.ServerError -> SyncResult.ServerError
    }

    private fun SyncResult.errorKind(): SyncErrorKind? = when (this) {
        SyncResult.Unauthorized -> SyncErrorKind.UNAUTHORIZED
        SyncResult.Offline -> SyncErrorKind.OFFLINE
        SyncResult.ServerError -> SyncErrorKind.SERVER_ERROR
        SyncResult.CursorStuck -> SyncErrorKind.CURSOR_STUCK
        SyncResult.BadResponse -> SyncErrorKind.BAD_RESPONSE
        SyncResult.LocalError -> SyncErrorKind.LOCAL_ERROR
        SyncResult.Success, SyncResult.NotConfigured -> null
    }

    private fun parseInstant(text: String): Instant? = try {
        Instant.parse(text)
    } catch (e: IllegalArgumentException) {
        null
    }

    companion object {
        const val DEFAULT_REVIEW_PAGE_SIZE = 1000

        /** Re-fetch window: Postgres `now()` is the transaction start, so a late commit stays visible. */
        val CURSOR_OVERLAP = 5.minutes

        const val REVIEW_CURSOR_KEY = "review_cursor"
        const val LAST_SYNC_AT_KEY = "last_sync_at"
        const val LAST_SYNC_ERROR_KEY = "last_sync_error"
        const val SERVER_REVIEWS_DUE_KEY = "server_reviews_due"
    }
}
