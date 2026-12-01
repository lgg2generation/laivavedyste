package lt.ekdev.learnunlock.domain

import lt.ekdev.learnunlock.text.Strings

/**
 * The home screen greeting for a local [hour] (0..23): morning 5..11,
 * afternoon 12..17, evening 18..4. (NFR-04)
 *
 * @throws IllegalArgumentException if [hour] is outside 0..23.
 */
fun greetingFor(hour: Int): String {
    require(hour in 0..23) { "hour must be in 0..23, was $hour" }
    return when (hour) {
        in 5..11 -> Strings.greetingMorning
        in 12..17 -> Strings.greetingAfternoon
        else -> Strings.greetingEvening
    }
}
