package lt.ekdev.learnunlock.speech

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import lt.ekdev.learnunlock.domain.speech.SpeechMode

/**
 * Speech for explain-back cards (FR-15): on-device recognition only, so no audio leaves
 * the device; the app gets only recognized text. Called on the main thread.
 */
interface SpeechInput {
    /** [SpeechMode.OnDevice] shows the microphone; [SpeechMode.TypeOnly] only the field. */
    val mode: StateFlow<SpeechMode>

    /** True while the recognizer listens. */
    val listening: StateFlow<Boolean>

    /** The current partial result, shown under the field and never stored; empty when none. */
    val partial: StateFlow<String>

    /** Re-reads availability and the permission (the card calls it when shown). */
    fun refresh()

    /**
     * Starts listening (asking for the microphone permission on the first tap); each final
     * result is passed to [onFinal]. Does nothing in [SpeechMode.TypeOnly].
     */
    fun start(onFinal: (String) -> Unit)

    /**
     * Edgar's "Stop listening": ends listening but keeps what was said; the final result
     * still reaches the `onFinal` given to [start].
     */
    fun stop()

    /**
     * Drops the recognizer at once, without a final result (the card leaves the screen,
     * the app goes to the background, typing only). Nothing pending is delivered afterwards.
     */
    fun cancel()
}

/** Typing only (iOS for now, and tests). */
object TypeOnlySpeechInput : SpeechInput {
    override val mode: StateFlow<SpeechMode> = MutableStateFlow(SpeechMode.TypeOnly).asStateFlow()
    override val listening: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()
    override val partial: StateFlow<String> = MutableStateFlow("").asStateFlow()
    override fun refresh() {}
    override fun start(onFinal: (String) -> Unit) {}
    override fun stop() {}
    override fun cancel() {}
}
