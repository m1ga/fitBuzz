package de.miga.fitbuzz

import org.junit.Assert.assertEquals
import org.junit.Test

class SilentTimeTest {
    private fun at(hour: Int, minute: Int = 0) = hour * 60 + minute

    @Test fun overMidnight() {
        val silent = { now: Int -> Buzzer.isSilent(now, at(23), at(8)) }
        assertEquals(true, silent(at(23)))
        assertEquals(true, silent(at(2, 30)))
        assertEquals(true, silent(at(7, 59)))
        assertEquals(false, silent(at(8)))
        assertEquals(false, silent(at(22, 59)))
        assertEquals(false, silent(at(12)))
    }

    @Test fun sameDay() {
        val silent = { now: Int -> Buzzer.isSilent(now, at(13), at(14, 30)) }
        assertEquals(false, silent(at(12, 59)))
        assertEquals(true, silent(at(13)))
        assertEquals(true, silent(at(14, 29)))
        assertEquals(false, silent(at(14, 30)))
    }

    @Test fun sameStartAndEndIsNeverSilent() {
        assertEquals(false, Buzzer.isSilent(at(9), at(9), at(9)))
    }
}
