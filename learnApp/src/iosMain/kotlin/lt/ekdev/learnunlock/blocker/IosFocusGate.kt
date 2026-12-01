package lt.ekdev.learnunlock.blocker

/** iOS cannot block other apps without Apple's Screen Time entitlement (parked, ADR-0001). */
object IosFocusGate : FocusGate {
    override val supported: Boolean = false

    override fun isEnabled(): Boolean = false

    override fun openServiceSettings() {}

    override fun openAppInfo() {}
}
