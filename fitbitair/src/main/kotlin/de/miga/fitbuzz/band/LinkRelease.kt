package de.miga.fitbuzz.band

/**
 * How long the app stays away from a Bluetooth link on which the band sends nothing.
 *
 * Android can show the band as connected while no data arrives. A new connection then uses the same dead link.
 * Android closes the link only some time after the last app lets go of it (about 1 s on a Pixel, 4 s on a
 * Samsung phone). So the next connection waits until Android reports the disconnect, but at least [MIN_MS]
 * and at most [MAX_MS], because a different app can hold the link.
 *
 * Adapted from `AirLinkRelease.kt` and `AirLinkReset.kt` of the MIT-licensed fitbit-air library. All times are
 * elapsed realtime in milliseconds.
 */
internal class LinkRelease {
    private var startedAt = 0L
    private var until = 0L

    fun begin(now: Long) {
        startedAt = now
        until = now + MAX_MS
    }

    /** Android closed the link at [now]. */
    fun disconnected(now: Long) {
        until = minOf(until, maxOf(startedAt + MIN_MS, now + SETTLE_MS))
    }

    /** The time until a new connection can start, or 0. */
    fun remaining(now: Long): Long = (until - now).coerceAtLeast(0L)

    companion object {
        const val MIN_MS = 2_500L
        const val SETTLE_MS = 500L
        const val MAX_MS = 10_000L
    }
}
