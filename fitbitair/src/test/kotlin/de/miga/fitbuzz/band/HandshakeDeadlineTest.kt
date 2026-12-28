package de.miga.fitbuzz.band

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandshakeDeadlineTest {
    @Test
    fun `a handshake without an error stalls after six seconds`() {
        assertEquals(16_000L, HandshakeDeadline(10_000).dueAt)
    }

    @Test
    fun `only the first lost race moves the retry`() {
        val deadline = HandshakeDeadline(10_000)
        assertTrue(deadline.lostRace(11_000))
        for (now in 11_000L..12_500L step 100) {
            assertFalse(deadline.lostRace(now))
            assertEquals(12_000L, deadline.dueAt)
        }
    }

    @Test
    fun `a late lost race does not delay the retry`() {
        val deadline = HandshakeDeadline(10_000)
        for (now in listOf(15_000L, 15_900L, 16_000L, 16_100L)) {
            assertFalse(deadline.lostRace(now))
            assertEquals(16_000L, deadline.dueAt)
        }
    }
}
