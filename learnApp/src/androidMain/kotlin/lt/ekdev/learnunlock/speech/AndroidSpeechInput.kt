package lt.ekdev.learnunlock.speech

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import lt.ekdev.learnunlock.domain.speech.MicPermission
import lt.ekdev.learnunlock.domain.speech.MicPermissions
import lt.ekdev.learnunlock.domain.speech.SpeechMode
import lt.ekdev.learnunlock.domain.speech.SpeechModes

/**
 * Explain-back speech on Android (FR-15, `add-explain-it-back` design §4). Only the
 * on-device recognizer (`SpeechRecognizer.createOnDeviceSpeechRecognizer`, Android 12+) is
 * ever created, so no audio leaves the device; without it the card offers typing only.
 * The app never captures audio itself: it receives recognized text, keeps partial results
 * only on screen and stores nothing from the recognizer. Errors end listening silently (no
 * recognizer text is shown). Main thread only. This is the only file that may use the
 * speech APIs (`scripts/check_no_audio_capture.py`).
 *
 * The microphone permission is asked on the first tap through the launcher [MainActivity]
 * registers ([attach]); [MicPermissions] decides from the request's result whether it was
 * refused for good. [MainActivity] cancels listening when the app goes to the background
 * and refreshes on resume.
 */
class AndroidSpeechInput(context: Context) : SpeechInput {

    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _mode = MutableStateFlow(SpeechMode.TypeOnly)
    private val _listening = MutableStateFlow(false)
    private val _partial = MutableStateFlow("")
    override val mode: StateFlow<SpeechMode> = _mode.asStateFlow()
    override val listening: StateFlow<Boolean> = _listening.asStateFlow()
    override val partial: StateFlow<String> = _partial.asStateFlow()

    private var activity: ComponentActivity? = null
    private var launcher: ActivityResultLauncher<String>? = null
    private var waitingForPermission: ((String) -> Unit)? = null
    private var rationaleBeforeRequest = false
    private var recognizer: SpeechRecognizer? = null
    private var stopRequested = false

    /** The activity on screen and its permission launcher (registered before it started). */
    fun attach(activity: ComponentActivity, launcher: ActivityResultLauncher<String>) {
        this.activity = activity
        this.launcher = launcher
        refresh()
    }

    fun detach(activity: ComponentActivity) {
        if (this.activity !== activity) return
        cancel()
        waitingForPermission = null
        this.activity = null
        launcher = null
    }

    /** The launcher's answer: stores whether it was a refusal for good, and listens right away when granted. */
    fun onPermissionResult(granted: Boolean) {
        val onFinal = waitingForPermission
        waitingForPermission = null
        val rationaleAfter = rationale()
        val result = MicPermissions.classify(granted, prefs.getBoolean(KEY_DENIED_BEFORE, false), rationaleBeforeRequest, rationaleAfter)
        prefs.edit()
            .putBoolean(KEY_DENIED_FOR_GOOD, result == MicPermission.Denied)
            .putBoolean(KEY_DENIED_BEFORE, prefs.getBoolean(KEY_DENIED_BEFORE, false) || !granted)
            .apply()
        refresh()
        if (granted && onFinal != null && _mode.value == SpeechMode.OnDevice && Build.VERSION.SDK_INT >= SpeechModes.MIN_ON_DEVICE_SDK) {
            listen(onFinal)
        }
    }

    override fun refresh() {
        val available = Build.VERSION.SDK_INT >= SpeechModes.MIN_ON_DEVICE_SDK && onDeviceAvailable()
        _mode.value = SpeechModes.choose(Build.VERSION.SDK_INT, available, permission())
        if (_mode.value == SpeechMode.TypeOnly) cancel()
    }

    override fun start(onFinal: (String) -> Unit) {
        refresh()
        if (_mode.value != SpeechMode.OnDevice || Build.VERSION.SDK_INT < SpeechModes.MIN_ON_DEVICE_SDK) return
        if (permission() == MicPermission.Granted) {
            listen(onFinal)
            return
        }
        val l = launcher ?: return
        waitingForPermission = onFinal
        rationaleBeforeRequest = rationale()
        try {
            l.launch(Manifest.permission.RECORD_AUDIO)
        } catch (e: Exception) {
            waitingForPermission = null
        }
    }

    // Edgar's "Stop listening": the recognizer finishes and still delivers what was said
    // (onResults or onError release it).
    override fun stop() {
        val r = recognizer ?: return
        stopRequested = true
        try {
            r.stopListening()
        } catch (e: Exception) {
            release()
        }
    }

    override fun cancel() {
        waitingForPermission = null
        release()
    }

    private fun release() {
        val r = recognizer
        recognizer = null
        stopRequested = false
        _listening.value = false
        _partial.value = ""
        if (r != null) {
            try {
                r.cancel()
                r.destroy()
            } catch (e: Exception) {
                // already gone
            }
        }
    }

    private fun rationale(): Boolean =
        activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == true

    private fun permission(): MicPermission {
        val granted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted && (prefs.getBoolean(KEY_DENIED_FOR_GOOD, false) || prefs.getBoolean(KEY_DENIED_BEFORE, false))) {
            // Granted (perhaps in Settings): earlier refusals no longer count.
            prefs.edit().remove(KEY_DENIED_FOR_GOOD).remove(KEY_DENIED_BEFORE).apply()
        }
        return MicPermissions.current(granted, prefs.getBoolean(KEY_DENIED_FOR_GOOD, false))
    }

    @RequiresApi(SpeechModes.MIN_ON_DEVICE_SDK)
    private fun onDeviceAvailable(): Boolean = try {
        SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    } catch (e: Exception) {
        false
    }

    @RequiresApi(SpeechModes.MIN_ON_DEVICE_SDK)
    private fun listen(onFinal: (String) -> Unit) {
        release()
        val r = try {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } catch (e: Exception) {
            return
        }
        recognizer = r
        r.setRecognitionListener(Listener(r, onFinal))
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, LANGUAGE)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        _listening.value = true
        try {
            r.startListening(intent)
        } catch (e: Exception) {
            release()
        }
    }

    private inner class Listener(private val owner: SpeechRecognizer, private val onFinal: (String) -> Unit) : RecognitionListener {
        private val current: Boolean get() = recognizer === owner

        override fun onPartialResults(partialResults: Bundle?) {
            if (current) _partial.value = firstResult(partialResults)
        }

        override fun onResults(results: Bundle?) {
            if (!current) return
            // What was said: the final result, or the last partial if the final one is empty.
            val text = firstResult(results).ifBlank { _partial.value }
            release()
            if (text.isNotBlank()) onFinal(text)
        }

        override fun onError(error: Int) {
            if (!current) return
            // After "Stop listening" the partial text shown is what was said; any other error
            // leaves the field as it is.
            val text = if (stopRequested) _partial.value else ""
            release()
            if (text.isNotBlank()) onFinal(text)
        }

        // The recognizer's audio buffer is never kept.
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun firstResult(bundle: Bundle?): String =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    companion object {
        private const val LANGUAGE = "en-US"
        private const val PREFS = "speech_input"
        private const val KEY_DENIED_FOR_GOOD = "mic_denied_for_good"
        private const val KEY_DENIED_BEFORE = "mic_denied_before"
    }
}
