package lt.ekdev.learnunlock.domain.speech

/** How the explain card takes an answer (FR-15). */
enum class SpeechMode {
    /** The on-device recognizer, plus typing. */
    OnDevice,

    /** Typing only: no on-device recognition, or the microphone was refused for good. */
    TypeOnly,
}

/** The microphone permission as the app sees it. */
enum class MicPermission { Granted, Requestable, Denied }

object SpeechModes {
    /** On-device recognition needs Android 12 (API 31). */
    const val MIN_ON_DEVICE_SDK = 31

    /**
     * [SpeechMode.OnDevice] only when the SDK is 31 or higher, on-device recognition is
     * available and the permission is granted or can still be asked; never a recognizer
     * that may use the network.
     */
    fun choose(sdkInt: Int, onDeviceAvailable: Boolean, permission: MicPermission): SpeechMode =
        if (sdkInt >= MIN_ON_DEVICE_SDK && onDeviceAvailable && permission != MicPermission.Denied) {
            SpeechMode.OnDevice
        } else {
            SpeechMode.TypeOnly
        }
}
