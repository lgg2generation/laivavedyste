package lt.ekdev.learnunlock.domain.blocker

import kotlinx.datetime.Instant

/**
 * One logged emergency unlock (FR-08): running while `startedAt <= now < endsAt`.
 * [label] names the blocked app or site it was started from ("Instagram"), never a URL.
 */
data class EmergencyUnlock(
    val id: String,
    val startedAt: Instant,
    val endsAt: Instant,
    val label: String,
)
