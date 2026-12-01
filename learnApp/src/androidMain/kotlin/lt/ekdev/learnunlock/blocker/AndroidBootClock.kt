package lt.ekdev.learnunlock.blocker

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import kotlin.random.Random

/**
 * [BootClock] on `SystemClock.elapsedRealtime()` (counts deep sleep, ignores clock changes)
 * and `Settings.Global.BOOT_COUNT`. Without a boot count, a random id per process: an
 * emergency unlock then ends with the app process, the safe side (FR-08).
 */
class AndroidBootClock(context: Context) : BootClock {
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()

    override val bootId: String = runCatching {
        "boot-" + Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
    }.getOrElse { "process-" + Random.nextLong().toString(16) }
}
