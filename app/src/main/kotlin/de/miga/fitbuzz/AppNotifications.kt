package de.miga.fitbuzz

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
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

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        lastText -= sbn.key
        buzzer.onAppNotificationRemoved(sbn.key, label(sbn.packageName))
    }

    override fun onListenerConnected() = buzzer.note("Notification access is on")

    /** Some phones disconnect a listener in the background. Ask Android to connect it again. */
    override fun onListenerDisconnected() {
        buzzer.note("Notification access was disconnected")
        runCatching { requestRebind(ComponentName(this, AppNotifications::class.java)) }
    }

    private fun label(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    companion object {
        /** The user allowed notification access for FitBuzz in the settings of Android. */
        fun allowed(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            val me = ComponentName(context, AppNotifications::class.java)
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
