package de.miga.fitbuzz

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Runs while "Buzz on incoming calls" is on. It listens to the call state and tells [Buzzer] when the phone
 * rings. A foreground service keeps the process alive, so Android shows its notification all the time.
 */
class CallService : Service() {
    private var calls: PhoneCalls? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
        } catch (error: Exception) {
            // Android refuses the service when a permission is missing.
            buzzer.note("Could not start the call listener: ${error.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (calls == null) {
            calls = PhoneCalls(this) { state ->
                when (state) {
                    CallState.RINGING -> onRinging()
                    CallState.IN_CALL, CallState.IDLE -> {
                        waitingForNumber = false
                        handler.removeCallbacks(noNumber)
                        number = null
                        buzzer.onCallEnded()
                    }
                }
            }.also { it.start() }
            // Android sends the number of the caller in this broadcast, to apps with the Call logs permission.
            ContextCompat.registerReceiver(
                this, numberReceiver, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
            )
            buzzer.note("Listening for incoming calls")
        }
        return START_STICKY
    }

    private val handler = Handler(Looper.getMainLooper())
    /** The number of the call that rings now, and when it arrived (elapsed realtime). */
    private var number: String? = null
    private var numberAt = 0L
    /** The phone rings and "only chosen contacts" is on, but the number did not arrive yet. */
    private var waitingForNumber = false
    private val noNumber = Runnable {
        if (!waitingForNumber) return@Runnable
        waitingForNumber = false
        // Without a number the caller cannot be a VIP contact, so the usual rules decide.
        if (!buzzer.onlyChosen) return@Runnable buzzer.onCallRinging()
        buzzer.note(
            if (canReadNumber(this)) "Call without a number: no buzz"
            else "Call: no buzz, because the Call logs permission is missing",
        )
    }

    private val numberReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getStringExtra(TelephonyManager.EXTRA_STATE) != TelephonyManager.EXTRA_STATE_RINGING) return
            // Android sends this broadcast two times, one time without the number.
            val incoming = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)?.takeIf { it.isNotBlank() } ?: return
            number = incoming
            numberAt = SystemClock.elapsedRealtime()
            if (waitingForNumber) decide()
        }
    }

    private fun onRinging() {
        // The number is needed to compare it with the chosen contacts, or to find a VIP contact in the silent time.
        val vipCheck = buzzer.silentVip && buzzer.inSilentTime() && canReadContacts(this)
        if (!buzzer.onlyChosen && !vipCheck) return buzzer.onCallRinging()
        waitingForNumber = true
        handler.removeCallbacks(noNumber)
        handler.postDelayed(noNumber, NUMBER_WAIT_MS)
        decide()
    }

    /** Rings the band if the number of the call is the number of a chosen contact. */
    private fun decide() {
        val incoming = number?.takeIf { SystemClock.elapsedRealtime() - numberAt < NUMBER_FRESH_MS } ?: return
        waitingForNumber = false
        handler.removeCallbacks(noNumber)
        if (buzzer.onlyChosen) {
            val contact = buzzer.contacts.firstOrNull { PhoneNumberUtils.compare(it.number, incoming) }
            if (contact == null) return buzzer.note("Call from a number that is not chosen: no buzz")
            buzzer.note("Call from ${contact.name}")
        }
        buzzer.onCallRinging(vip = buzzer.silentVip && isStarred(incoming))
    }

    /** The number belongs to a contact that the user marked with a star (a favorite) in the contacts app. */
    private fun isStarred(incoming: String): Boolean {
        if (!canReadContacts(this)) return false
        return runCatching {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(incoming))
            contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.STARRED), null, null, null)?.use { c ->
                var starred = false
                while (c.moveToNext()) if (c.getInt(0) == 1) starred = true
                starred
            } ?: false
        }.getOrDefault(false)
    }

    override fun onDestroy() {
        if (calls != null) runCatching { unregisterReceiver(numberReceiver) }
        handler.removeCallbacks(noNumber)
        calls?.stop()
        calls = null
        buzzer.note("Stopped listening for incoming calls")
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_listener), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_buzz)
            .setContentTitle(getString(R.string.listener_title))
            .setContentText(getString(R.string.tagline))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "listener"
        private const val NOTIFICATION_ID = 1
        /** How long a ringing call waits for its number. */
        private const val NUMBER_WAIT_MS = 3_000L
        /** A number older than this belongs to an earlier call. */
        private const val NUMBER_FRESH_MS = 5_000L

        /** Android gives the number of a caller only to apps with the Call logs permission. */
        fun canReadNumber(context: Context) =
            context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

        /** The star of a contact is in the contact list, which needs the Contacts permission. */
        fun canReadContacts(context: Context) =
            context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

        /** All permissions that the service needs are granted. */
        fun canRun(context: Context) = PhoneCalls.granted(context) && context.buzzer.hasBluetoothPermission()

        fun start(context: Context) {
            if (canRun(context)) ContextCompat.startForegroundService(context, Intent(context, CallService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallService::class.java))
        }
    }
}

/** Starts the call listener again after the phone starts or FitBuzz is updated. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (context.buzzer.enabled) runCatching { CallService.start(context) }
    }
}
