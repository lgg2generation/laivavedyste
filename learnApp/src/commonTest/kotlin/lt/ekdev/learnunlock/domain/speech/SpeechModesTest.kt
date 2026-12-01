package lt.ekdev.learnunlock.domain.speech

import kotlin.test.Test
import kotlin.test.assertEquals

/** FR-15: speech is on-device only; everything else types. */
class SpeechModesTest {

    @Test
    fun fr15_choosingTheSpeechMode() {
        assertEquals(SpeechMode.OnDevice, SpeechModes.choose(31, true, MicPermission.Granted))
        assertEquals(SpeechMode.OnDevice, SpeechModes.choose(34, true, MicPermission.Requestable))
        assertEquals(SpeechMode.TypeOnly, SpeechModes.choose(30, true, MicPermission.Granted))
        assertEquals(SpeechMode.TypeOnly, SpeechModes.choose(34, false, MicPermission.Granted))
        assertEquals(SpeechMode.TypeOnly, SpeechModes.choose(34, true, MicPermission.Denied))
    }
}
