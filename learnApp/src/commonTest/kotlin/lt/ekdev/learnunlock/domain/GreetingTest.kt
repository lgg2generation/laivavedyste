package lt.ekdev.learnunlock.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import lt.ekdev.learnunlock.text.Strings

class GreetingTest {

    @Test
    fun nfr04_morningGreetingFrom5To11() {
        for (hour in 5..11) assertEquals(Strings.greetingMorning, greetingFor(hour), "hour $hour")
        assertEquals("Good morning", greetingFor(5))
    }

    @Test
    fun nfr04_afternoonGreetingFrom12To17() {
        for (hour in 12..17) assertEquals(Strings.greetingAfternoon, greetingFor(hour), "hour $hour")
        assertEquals("Good afternoon", greetingFor(12))
    }

    @Test
    fun nfr04_eveningGreetingFrom18To4() {
        for (hour in (18..23) + (0..4)) assertEquals(Strings.greetingEvening, greetingFor(hour), "hour $hour")
        assertEquals("Good evening", greetingFor(18))
    }

    @Test
    fun nfr04_greetingBoundaries() {
        assertEquals(Strings.greetingEvening, greetingFor(4))
        assertEquals(Strings.greetingMorning, greetingFor(5))
        assertEquals(Strings.greetingMorning, greetingFor(11))
        assertEquals(Strings.greetingAfternoon, greetingFor(12))
        assertEquals(Strings.greetingAfternoon, greetingFor(17))
        assertEquals(Strings.greetingEvening, greetingFor(18))
        assertEquals(Strings.greetingEvening, greetingFor(23))
        assertEquals(Strings.greetingEvening, greetingFor(0))
    }

    @Test
    fun nfr04_invalidHourIsRejected() {
        assertFailsWith<IllegalArgumentException> { greetingFor(-1) }
        assertFailsWith<IllegalArgumentException> { greetingFor(24) }
    }
}
