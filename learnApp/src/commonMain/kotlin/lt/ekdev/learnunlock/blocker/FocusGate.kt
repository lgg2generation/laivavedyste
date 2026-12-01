package lt.ekdev.learnunlock.blocker

/**
 * The platform's app blocker as the shared UI needs it (copied from Laivavedys's
 * `FocusGate`, as an injected interface). Android: the accessibility service; iOS: a stub.
 */
interface FocusGate {
    /** The platform can block apps; the home blocker card is hidden when false. */
    val supported: Boolean

    /** The blocking service is switched on in the system settings. */
    fun isEnabled(): Boolean

    /** Opens the system screen where the blocking service is switched on. */
    fun openServiceSettings()

    /** Opens this app's info page (needed once to allow restricted settings for a sideloaded APK). */
    fun openAppInfo()
}
