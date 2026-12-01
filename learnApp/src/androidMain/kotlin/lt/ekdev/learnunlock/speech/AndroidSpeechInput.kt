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
import lt.ekdev.learnunlock.domain.speech.SpeechMode
import lt.ekdev.learnunlock.domain.speech.SpeechModes

/**
 * Explain-back speech on Android (FR-15, `add-explain-it-back` design §4). Only the
 * on-device recognizer (`SpeechRecognizer.createOnDeviceSpeechRecognizer`, Android 12+) is
 * ever created, so no audio leaves the device; without it the card offers typing only.
 * The app never captures audio itself: it receives recognized text, keeps partial results
 * only on screen and stores nothing from the recognizer. Errors end listening silently (no
 * recognizer text is shown). Main thread only.
 *
 * The microphone permission is asked on the first tap through the launcher [MainActivity]
 * registers ([attach]); a stored "asked once" flag and the activity's rationale flag tell
 * a permission that can still be asked from one refused for good.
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
    private var recognizer: SpeechRecognizer? = null

    /** The activity on screen and its permission launcher (registered before it started). */
    fun attach(activity: ComponentActivity, launcher: ActivityResultLauncher<String>) {
        this.activity = activity
        this.launcher = launcher
        refresh()
    }

    fun detach(activity: ComponentActivity) {
        if (this.activity !== activity) return
        stop()
        waitingForPermission = null
        this.activity = null
        launcher = null
    }

    /** The launcher's answer: listen right away when the permission was granted. */
    fun onPermissionResult(granted: Boolean) {
        val onFinal = waitingForPermission
        waitingForPermission = null
        refresh()
        if (granted && onFinal != null && _mode.value == SpeechMode.OnDevice && Build.VERSION.SDK_INT >= ON_DEVICE_SDK) {
            listen(onFinal)
        }
    }

    override fun refresh() {
        val available = Build.VERSION.SDK_INT >= ON_DEVICE_SDK && onDeviceAvailable()
        _mode.value = SpeechModes.choose(Build.VERSION.SDK_INT, available, permission())
        if (_mode.value == SpeechMode.TypeOnly) stop()
    }

    override fun start(onFinal: (String) -> Unit) {
        refresh()
        if (_mode.value != SpeechMode.OnDevice || Build.VERSION.SDK_INT < ON_DEVICE_SDK) return
        if (permission() == MicPermission.Granted) {
            listen(onFinal)
            return
        }
        val l = launcher ?: return
        waitingForPermission = onFinal
        prefs.edit().putBoolean(KEY_ASKED, true).apply()
        try {
            l.launch(Manifest.permission.RECORD_AUDIO)
        } catch (e: Exception) {
            waitingForPermission = null
        }
    }

    override fun stop() {
        val r = recognizer
        recognizer = null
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

    private fun permission(): MicPermission {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            return MicPermission.Granted
        }
        if (!prefs.getBoolean(KEY_ASKED, false)) return MicPermission.Requestable
        val canAskAgain = activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == true
        return if (canAskAgain) MicPermission.Requestable else MicPermission.Denied
    }

    @RequiresApi(ON_DEVICE_SDK)
    private fun onDeviceAvailable(): Boolean = try {
        SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    } catch (e: Exception) {
        false
    }

    @RequiresApi(ON_DEVICE_SDK)
    private fun listen(onFinal: (String) -> Unit) {
        stop()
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
            stop()
        }
    }

    private inner class Listener(private val owner: SpeechRecognizer, private val onFinal: (String) -> Unit) : RecognitionListener {
        private val current: Boolean get() = recognizer === owner

        override fun onPartialResults(partialResults: Bundle?) {
            if (current) _partial.value = firstResult(partialResults)
        }

        override fun onResults(results: Bundle?) {
            if (!current) return
            val text = firstResult(results)
            stop()
            if (text.isNotBlank()) onFinal(text)
        }

        override fun onError(error: Int) {
            if (current) stop()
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
        private const val ON_DEVICE_SDK = 31
        private const val LANGUAGE = "en-US"
        private const val PREFS = "speech_input"
        private const val KEY_ASKED = "mic_permission_asked"
    }
}
