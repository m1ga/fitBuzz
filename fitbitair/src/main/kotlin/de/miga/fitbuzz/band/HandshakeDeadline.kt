package de.miga.fitbuzz.band

/**
 * The time at which one handshake attempt counts as stalled and the next attempt starts.
 *
 * Adapted from `AirHandshakeDeadline.kt` of the MIT-licensed fitbit-air library. All times are uptime in
 * milliseconds, the clock of `Handler.postAtTime`.
 */
internal class HandshakeDeadline(startedAt: Long) {
    var dueAt = startedAt + STALL_MS
        private set

    /**
     * The handshake lost the race against Google Health at [now], so the retry can start sooner. Returns false
     * when the planned retry is already as early: a late or repeated error must not delay it.
     */
    fun lostRace(now: Long): Boolean {
        val earlier = now + LOST_RACE_RETRY_MS
        if (earlier >= dueAt) return false
        dueAt = earlier
        return true
    }

    companion object {
        const val STALL_MS = 6_000L
        const val LOST_RACE_RETRY_MS = 1_000L
    }
}
