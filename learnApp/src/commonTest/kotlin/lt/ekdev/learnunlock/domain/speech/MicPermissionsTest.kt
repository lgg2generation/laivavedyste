package lt.ekdev.learnunlock.domain.speech

import kotlin.test.Test
import kotlin.test.assertEquals
import lt.ekdev.learnunlock.domain.speech.MicPermission.Denied
import lt.ekdev.learnunlock.domain.speech.MicPermission.Granted
import lt.ekdev.learnunlock.domain.speech.MicPermission.Requestable

/** FR-15: the microphone counts as refused for good only after a real denial. */
class MicPermissionsTest {

    @Test
    fun fr15_classifyingARequestResult() {
        // (granted, deniedBefore, rationaleBefore, rationaleAfter) to expected
        val cases = listOf(
            listOf(true, false, false, false) to Granted,
            listOf(true, true, true, false) to Granted,
            listOf(false, false, false, true) to Requestable, // first "Deny": Android offers the rationale
            listOf(false, false, false, false) to Requestable, // first dialog dismissed
            listOf(false, true, true, false) to Denied, // denied again after the rationale: "don't ask again"
            listOf(false, false, true, false) to Denied, // rationale before, none after
            listOf(false, true, false, false) to Denied, // a second denial without the rationale
            listOf(false, true, true, true) to Requestable, // denied, but still askable
        )
        for ((args, expected) in cases) {
            assertEquals(expected, MicPermissions.classify(args[0], args[1], args[2], args[3]), "$args")
        }
    }

    @Test
    fun fr15_thePermissionNow() {
        assertEquals(Granted, MicPermissions.current(granted = true, deniedForGood = true))
        assertEquals(Denied, MicPermissions.current(granted = false, deniedForGood = true))
        assertEquals(Requestable, MicPermissions.current(granted = false, deniedForGood = false))
    }
}
