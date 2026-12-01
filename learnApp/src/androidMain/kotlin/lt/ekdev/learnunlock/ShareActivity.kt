package lt.ekdev.learnunlock

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import lt.ekdev.learnunlock.domain.share.ShareResult
import lt.ekdev.learnunlock.domain.share.shareToast

/**
 * The share-sheet target for links (FR-12, `add-share-intent` design §4). No screen of its
 * own: it reads `EXTRA_TEXT` and `EXTRA_SUBJECT` (untrusted text from any app), closes at once
 * and hands them to the share outbox in the app's scope; the result is shown as a toast from
 * the application context when the send attempt ends. Logs nothing.
 */
class ShareActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val share = intent
        if (savedInstanceState != null || share == null || share.action != Intent.ACTION_SEND || !isPlainText(share.type)) {
            finish()
            return
        }
        val text = readText(share, Intent.EXTRA_TEXT, MAX_TEXT_CHARS)
        val subject = readText(share, Intent.EXTRA_SUBJECT, MAX_SUBJECT_CHARS)
        val app = applicationContext
        val deps = AppGraph.get(app)
        // Done with the intent: close now, so the sharing app is back in front. The share is
        // stored and sent in the app's scope, which holds no reference to this activity.
        finish()
        AppGraph.scope.launch {
            val result: ShareResult? = try {
                deps.shares.submit(text, subject)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null // a failing local store: no message (its text is never shown)
            }
            // AppGraph.scope runs on the main thread.
            if (result != null) Toast.makeText(app, shareToast(result), Toast.LENGTH_SHORT).show()
        }
    }

    private fun isPlainText(type: String?): Boolean =
        type?.substringBefore(';')?.trim()?.equals("text/plain", ignoreCase = true) == true

    /** The extra as text, cut to [max] characters before anything parses it; null when absent or unreadable. */
    private fun readText(intent: Intent, key: String, max: Int): String? = try {
        intent.getCharSequenceExtra(key)?.let { cs -> cs.subSequence(0, minOf(cs.length, max)).toString() }
    } catch (e: Exception) {
        null // a malformed extra from the sending app
    }

    private companion object {
        const val MAX_TEXT_CHARS = 100_000
        const val MAX_SUBJECT_CHARS = 10_000
    }
}
