package de.miga.fitbuzz

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager

enum class CallState { IDLE, RINGING, IN_CALL }

/**
 * The call state of the phone (SIM calls), from Android's telephony service. Only the state is read, never
 * the number. Adapted from `RelayPhoneCalls.kt` in the example app of the MIT-licensed fitbit-air library
 * (github.com/ThoreKoritzius/fitbit-air).
 *
 * One registration per SIM, so a call on either SIM of a dual-SIM phone is seen. Call from the main thread.
 */
class PhoneCalls(private val context: Context, private val onChange: (CallState) -> Unit) {
    private val registrations = mutableListOf<() -> Unit>()
    private val tracker = CallTracker()
    private var state = CallState.IDLE

    fun start() {
        if (!granted(context) || registrations.isNotEmpty()) return
        runCatching { activeSubscriptions().forEach(::listen) }.onFailure { stop() }
    }

    fun stop() {
        registrations.forEach { runCatching(it) }
        registrations.clear()
        tracker.clear()
        publish(CallState.IDLE)
    }

    private fun activeSubscriptions(): Set<Int> = runCatching {
        context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList?.map { it.subscriptionId }
    }.getOrNull().orEmpty().toSet().ifEmpty { setOf(SubscriptionManager.INVALID_SUBSCRIPTION_ID) }

    private fun listen(id: Int) {
        val base = context.getSystemService(TelephonyManager::class.java) ?: return
        val telephony = if (id == SubscriptionManager.INVALID_SUBSCRIPTION_ID) base else base.createForSubscriptionId(id)
        if (Build.VERSION.SDK_INT >= 31) {
            val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) = publish(tracker.update(id, state))
            }
            telephony.registerTelephonyCallback(context.mainExecutor, callback)
            registrations += { telephony.unregisterTelephonyCallback(callback) }
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) = publish(tracker.update(id, state))
            }
            @Suppress("DEPRECATION")
            telephony.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
            @Suppress("DEPRECATION")
            registrations += { telephony.listen(listener, PhoneStateListener.LISTEN_NONE) }
        }
    }

    private fun publish(next: CallState) {
        if (next == state) return
        state = next
        onChange(next)
    }

    companion object {
        fun granted(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * Combines the call state of each SIM. Android reports RINGING for a new call and also for a call that waits
 * during another call. A SIM that went off-hook stays in a call until it is idle again, so a waiting call
 * does not ring the band.
 */
class CallTracker {
    private val states = mutableMapOf<Int, Int>()
    private val inCall = mutableSetOf<Int>()

    fun update(subscription: Int, state: Int): CallState {
        when (state) {
            TelephonyManager.CALL_STATE_OFFHOOK -> inCall += subscription
            TelephonyManager.CALL_STATE_IDLE -> inCall -= subscription
        }
        states[subscription] = state
        return when {
            inCall.isNotEmpty() -> CallState.IN_CALL
            TelephonyManager.CALL_STATE_RINGING in states.values -> CallState.RINGING
            else -> CallState.IDLE
        }
    }

    fun clear() {
        states.clear()
        inCall.clear()
    }
}
