package de.miga.fitbuzz

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Sees the notifications of all apps, when the user allows notification access, and tells [Buzzer] about a
 * new one from a chosen app. It reads which app posted and whether the notification is new. It stores no text.
 */
class AppNotifications : NotificationListenerService() {
    /** A hash of the last text for each notification, so an update without new text does not buzz again. */
    private val lastText = HashMap<String, Int>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg in WHATSAPP && buzzer.whatsAppCalls && onWhatsAppCall(sbn)) return
        if (pkg == packageName || pkg !in buzzer.apps) return
        val n = sbn.notification
        // Not a new event for the user: a running task (a call screen, a download, music) or the header of a group.
        if (n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_GROUP_SUMMARY) != 0) return
        val extras = n.extras
        val text = listOf(
            extras.getCharSequence(Notification.EXTRA_TITLE),
            extras.getCharSequence(Notification.EXTRA_TEXT),
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
        ).joinToString("\u0000").hashCode()
        val before = lastText.put(sbn.key, text)
        if (lastText.size > 500) lastText.clear()
        if (before == text) return
        // An update that the app marked as silent.
        if (before != null && n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0) return
        // A notification that the phone shows without sound, such as a muted chat.
        val ranking = Ranking()
        if (currentRanking?.getRanking(sbn.key, ranking) == true && ranking.importance < NotificationManager.IMPORTANCE_DEFAULT) return
        buzzer.onAppNotification(pkg, label(pkg), sbn.key)
    }

    /** The key of the notification of the WhatsApp call that rings now. */
    private var ringingKey: String? = null
    /** The key of the last call notification that did not ring, so the log shows it one time. */
    private var quietKey: String? = null
    /** The band rings for the call of [ringingKey]. False after the audio mode showed that the ringing stopped. */
    private var bandRings = false
    private val callAudio by lazy {
        CallAudio(this) { reason ->
            buzzer.note("WhatsApp call $reason (audio mode)")
            // [ringingKey] stays, so a late update of the notification does not ring again.
            stopBand()
        }
    }

    /** Rings the band for an incoming WhatsApp call. False: the notification is not about a running call. */
    private fun onWhatsAppCall(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        val callType = n.extras.getInt(Notification.EXTRA_CALL_TYPE, 0)
        val actions = n.actions?.size ?: 0
        val running = n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0
        val kind = CallNotice.of(
            isCall = n.category == Notification.CATEGORY_CALL,
            callType = callType,
            fullScreen = n.fullScreenIntent != null,
            running = running,
            timer = n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER),
            actions = actions,
        )
        when (kind) {
            CallNotice.NONE -> return false
            CallNotice.NOT_RINGING -> {
                if (quietKey != sbn.key) buzzer.note("WhatsApp call that does not ring (type $callType, $actions buttons)")
                quietKey = sbn.key
                endWhatsAppCall()
            }
            CallNotice.RINGING -> {
                // WhatsApp updates the notification while the call rings.
                if (ringingKey == sbn.key) return true
                ringingKey = sbn.key
                quietKey = null
                buzzer.note("WhatsApp call (type $callType, $actions buttons)")
                val caller = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
                // WhatsApp gives no number, so the name is compared.
                if (buzzer.onlyChosen && buzzer.contacts.none { it.name.trim().equals(caller, ignoreCase = true) }) {
                    buzzer.note("WhatsApp call from a name that is not chosen: no buzz")
                } else {
                    bandRings = true
                    callAudio.start()
                    buzzer.onCallRinging()
                }
            }
        }
        return true
    }

    private fun endWhatsAppCall() {
        if (ringingKey == null) return
        ringingKey = null
        stopBand()
    }

    private fun stopBand() {
        callAudio.stop()
        if (!bandRings) return
        bandRings = false
        buzzer.onCallEnded()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.key == ringingKey) endWhatsAppCall()
        if (sbn.key == quietKey) quietKey = null
        lastText -= sbn.key
        buzzer.onAppNotificationRemoved(sbn.key, label(sbn.packageName))
    }

    override fun onListenerConnected() = buzzer.note("Notification access is on")

    /** Some phones disconnect a listener in the background. Ask Android to connect it again. */
    override fun onListenerDisconnected() {
        buzzer.note("Notification access was disconnected")
        // The end of the call would not arrive any more.
        endWhatsAppCall()
        runCatching { requestRebind(ComponentName(this, AppNotifications::class.java)) }
    }

    private fun label(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    companion object {
        /** WhatsApp and WhatsApp Business. */
        private val WHATSAPP = setOf("com.whatsapp", "com.whatsapp.w4b")

        /** The user allowed notification access for FitBuzz in the settings of Android. */
        fun allowed(context: Context): Boolean {
            val me = ComponentName(context, AppNotifications::class.java)
            if (Build.VERSION.SDK_INT >= 27) {
                // The list in the settings below can be out of date, so ask Android directly.
                runCatching { context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(me) }
                    .onSuccess { return it }
            }
            val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}

/** What a notification says about a call. */
enum class CallNotice {
    NONE, RINGING, NOT_RINGING;

    companion object {
        /**
         * [callType] is the type of Android's call style (Android 12 and later): 1 incoming, 2 ongoing,
         * 3 screening, 0 when the app does not use that style. Without it, a call rings if its notification
         * opens a full screen, or if it has two buttons (decline and answer) and no [timer] of a call that runs.
         */
        fun of(isCall: Boolean, callType: Int, fullScreen: Boolean, running: Boolean, timer: Boolean, actions: Int): CallNotice = when {
            callType == 1 || callType == 3 -> RINGING
            callType == 2 -> NOT_RINGING
            !isCall -> NONE
            fullScreen -> RINGING
            // For example a missed call. The rules for app notifications apply.
            !running -> NONE
            actions >= 2 && !timer -> RINGING
            else -> NOT_RINGING
        }
    }
}
