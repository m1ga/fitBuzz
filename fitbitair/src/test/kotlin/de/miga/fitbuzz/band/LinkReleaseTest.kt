package de.miga.fitbuzz.band

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkReleaseTest {
    @Test fun noReleaseNoWait() = assertEquals(0L, LinkRelease().remaining(1_000L))

    @Test fun waitsForTheLimitWithoutADisconnect() {
        val release = LinkRelease().apply { begin(1_000L) }
        assertEquals(10_000L, release.remaining(1_000L))
        assertEquals(0L, release.remaining(11_000L))
    }

    @Test fun anEarlyDisconnectKeepsTheMinimum() {
        val release = LinkRelease().apply { begin(1_000L); disconnected(1_100L) }
        assertEquals(2_400L, release.remaining(1_100L))
    }

    @Test fun aLaterDisconnectAddsAShortPause() {
        val release = LinkRelease().apply { begin(1_000L); disconnected(5_000L) }
        assertEquals(500L, release.remaining(5_000L))
    }

    @Test fun aDisconnectNeverExtendsTheWait() {
        val release = LinkRelease().apply { begin(1_000L); disconnected(10_900L) }
        assertEquals(100L, release.remaining(10_900L))
        release.disconnected(20_000L)
        assertEquals(0L, release.remaining(20_000L))
    }
}
