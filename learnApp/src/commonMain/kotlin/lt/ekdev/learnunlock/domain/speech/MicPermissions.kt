package lt.ekdev.learnunlock.domain.speech

/**
 * The microphone permission's state for explain-back speech (FR-15), decided from what
 * Android reports; the Android code only reads the flags and stores the result.
 */
object MicPermissions {

    /** The permission now: granted, refused for good (the stored result of [classify]), or still askable. */
    fun current(granted: Boolean, deniedForGood: Boolean): MicPermission = when {
        granted -> MicPermission.Granted
        deniedForGood -> MicPermission.Denied
        else -> MicPermission.Requestable
    }

    /**
     * The result of one permission request. Refused for good only after a denial: Android
     * stopped offering the rationale after offering it before the request ("don't ask
     * again", or Android 11+'s second denial), or a denial without the rationale after an
     * earlier denial ([deniedBefore]). A first dismissed dialog (denied, no rationale before
     * or after) stays [MicPermission.Requestable], and so does any denial after which
     * Android still offers the rationale.
     */
    fun classify(granted: Boolean, deniedBefore: Boolean, rationaleBefore: Boolean, rationaleAfter: Boolean): MicPermission = when {
        granted -> MicPermission.Granted
        rationaleAfter -> MicPermission.Requestable
        rationaleBefore || deniedBefore -> MicPermission.Denied
        else -> MicPermission.Requestable
    }
}
