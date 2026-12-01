package lt.ekdev.learnunlock.blocker

import kotlin.random.Random
import kotlin.time.TimeSource

/**
 * Time since boot that keeps running in deep sleep and ignores wall-clock changes, and an id
 * of the current boot (FR-08). An emergency unlock stores its end on this clock with the boot
 * id; after a restart the stored end counts only on the same boot, otherwise the unlock ends.
 */
interface BootClock {
    /** Milliseconds since boot, including deep sleep (Android: `SystemClock.elapsedRealtime()`). */
    fun elapsedMs(): Long

    /** Differs after every reboot (Android: `Settings.Global.BOOT_COUNT`). */
    val bootId: String
}

/**
 * Fallback where the platform has no boot clock (iOS for now): process-relative time and a
 * random id per process, so an emergency never survives an app restart.
 */
class ProcessBootClock : BootClock {
    private val start = TimeSource.Monotonic.markNow()

    override fun elapsedMs(): Long = start.elapsedNow().inWholeMilliseconds

    override val bootId: String = "process-" + Random.nextLong().toString(16)
}
