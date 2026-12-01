package lt.ekdev.learnunlock.blocker

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** [FocusGate] on Android's accessibility settings (copied from Laivavedys's `FocusGate.android.kt`). */
class AndroidFocusGate(private val context: Context) : FocusGate {
    override val supported: Boolean = true

    override fun isEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        val me = ComponentName(context, BlockerService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    override fun openServiceSettings() {
        open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    override fun openAppInfo() {
        open(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", context.packageName, null)),
        )
    }

    private fun open(intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
