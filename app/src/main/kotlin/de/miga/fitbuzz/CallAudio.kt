package de.miga.fitbuzz

import android.content.Context
import android.media.AudioManager
import android.os.Build

/**
 * Watches the audio mode of the phone while a WhatsApp call rings, and reports one time that the call was
 * answered or stopped ringing. WhatsApp can update its notification later than that. It needs Android 12 or
 * later and no permission; on older versions it does nothing.
 *
 * Adapted from `RelayCallAudio.kt` in the example app of the MIT-licensed fitbit-air library
 * (github.com/ThoreKoritzius/fitbit-air).
 */
class CallAudio(private val context: Context, private val onStopped: (String) -> Unit) {
    private var unregister: (() -> Unit)? = null

    fun start() {
        stop()
        if (Build.VERSION.SDK_INT < 31) return
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        var mode = audio.mode
        val listener = AudioManager.OnModeChangedListener { next ->
            val reason = stopReason(mode, next)
            mode = next
            // A change that was already in the queue can arrive after stop().
            if (reason != null && unregister != null) {
                stop()
                onStopped(reason)
            }
        }
        runCatching {
            audio.addOnModeChangedListener(context.mainExecutor, listener)
            unregister = { audio.removeOnModeChangedListener(listener) }
        }
    }

    fun stop() {
        unregister?.let { runCatching(it) }
        unregister = null
    }

    companion object {
        /** Why a change of the audio mode ends the ring, or null when the call can still ring. */
        fun stopReason(before: Int, now: Int): String? = when {
            before == now -> null
            now == AudioManager.MODE_IN_COMMUNICATION -> "answered"
            before == AudioManager.MODE_RINGTONE && now == AudioManager.MODE_NORMAL -> "stopped ringing"
            else -> null
        }
    }
}
