package de.miga.fitbuzz

import android.media.AudioManager.MODE_IN_COMMUNICATION
import android.media.AudioManager.MODE_NORMAL
import android.media.AudioManager.MODE_RINGTONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallAudioTest {
    @Test fun anAnswerOrTheEndOfTheRingtoneStops() {
        assertEquals("answered", CallAudio.stopReason(MODE_RINGTONE, MODE_IN_COMMUNICATION))
        assertEquals("answered", CallAudio.stopReason(MODE_NORMAL, MODE_IN_COMMUNICATION))
        assertEquals("stopped ringing", CallAudio.stopReason(MODE_RINGTONE, MODE_NORMAL))
    }

    @Test fun theStartOfTheRingtoneDoesNotStop() {
        assertNull(CallAudio.stopReason(MODE_NORMAL, MODE_RINGTONE))
        // A second call rings while a call runs.
        assertNull(CallAudio.stopReason(MODE_IN_COMMUNICATION, MODE_IN_COMMUNICATION))
        assertNull(CallAudio.stopReason(MODE_IN_COMMUNICATION, MODE_NORMAL))
    }
}
