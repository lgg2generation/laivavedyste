package lt.ekdev.learnunlock.text

/**
 * Every string shown in the Compose UI, in English (NFR-04).
 * Add each new string to [all] too, so the test checks it.
 */
object Strings {
    const val appTitle = "Learn to Unlock"

    const val greetingMorning = "Good morning"
    const val greetingAfternoon = "Good afternoon"
    const val greetingEvening = "Good evening"

    const val todaySessionTitle = "Today's session"
    const val todaySessionPlaceholder = "Your lessons and review cards will appear here."

    val all: List<String> = listOf(
        appTitle,
        greetingMorning,
        greetingAfternoon,
        greetingEvening,
        todaySessionTitle,
        todaySessionPlaceholder,
    )
}
