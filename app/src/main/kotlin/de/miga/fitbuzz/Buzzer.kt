package de.miga.fitbuzz

import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.car.app.connection.CarConnection
import de.miga.fitbuzz.band.AirClient
import de.miga.fitbuzz.band.RingResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class FitBuzzApp : Application() {
    lateinit var buzzer: Buzzer
        private set

    override fun onCreate() {
        super.onCreate()
        buzzer = Buzzer(this)
    }
}

/**
 * A rhythm: [gaps] holds the time in milliseconds after each buzz, and repeats from the start.
 * The band merges buzzes that are less than about 250 ms apart, so no gap is that short.
 */
enum class Pattern(@StringRes val label: Int, val gaps: List<Long>) {
    STEADY(R.string.pattern_steady, listOf(1_000L)),
    FAST(R.string.pattern_fast, listOf(500L)),
    RAPID(R.string.pattern_rapid, listOf(250L)),
    SLOW(R.string.pattern_slow, listOf(2_000L)),
    PAIRS(R.string.pattern_pairs, listOf(450L, 1_500L)),
    TRIPLES(R.string.pattern_triples, listOf(450L, 450L, 1_500L)),
}

/** A person and one phone number of that person. */
data class Contact(val name: String, val number: String)

val Context.buzzer: Buzzer get() = (applicationContext as FitBuzzApp).buzzer

/**
 * Decides when the band rings. One [AirClient] serves the call service and the test button, because the band
 * accepts one session at a time. Everything runs on the main thread.
 */
class Buzzer(private val app: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = app.getSharedPreferences("fitbuzz", Context.MODE_PRIVATE)
    private val client = AirClient(app) { note("  $it") }

    /** The processor must stay awake during a ring, because the timers stop when it sleeps. */
    private val awake = app.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FitBuzz:ring").apply { setReferenceCounted(false) }

    private val logState = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = logState

    /** Removes all lines from the log that the Log tab shows. Logcat keeps its lines. */
    fun clearLog() {
        logState.value = emptyList()
    }

    private val busyState = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = busyState

    /** A call rings now and the band must ring for it. */
    private var callRinging = false
    /** The ring that runs now is the ring of a call, not a test. */
    private var ringIsCall = false
    private var attempts = 0
    /** The buzzes that the ring of this call still owes, or null when the call buzzes until it ends. */
    private var callBuzzesLeft: Int? = null
    private val retry = Runnable { startCallRing() }
    /** The ring that runs now is the buzz of an app notification. */
    private var ringIsApp = false
    private var appAttempts = 0
    private val appRetry = Runnable { startAppBuzz() }
    /** [appRetry] is in the queue of the handler. */
    private var appRetryWaits = false
    private val lastAppBuzz = HashMap<String, Long>()
    /** The notifications that wait for [waitSeconds] before they buzz, by the key of the notification. */
    private val waiting = HashMap<String, Runnable>()

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()

    /** True: no call and no app notification buzzes, until the user turns the switch off again. A test still buzzes. */
    var muted: Boolean
        get() = prefs.getBoolean("muted", false)
        set(value) {
            prefs.edit().putBoolean("muted", value).apply()
            note(if (value) "Mute on" else "Mute off")
            if (value) silence()
        }

    /** Ends the buzz of a call or an app notification that runs now, and drops the buzzes that wait. A test continues. */
    private fun silence() {
        callRinging = false
        handler.removeCallbacks(retry)
        handler.removeCallbacks(appRetry)
        appRetryWaits = false
        waiting.values.forEach(handler::removeCallbacks)
        waiting.clear()
        if (client.busy) {
            if (ringIsCall || ringIsApp) client.stopRing()
        } else release()
    }

    /** The package names of the apps whose notifications make the band buzz. */
    var apps: Set<String>
        get() = prefs.getStringSet("apps", emptySet()).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet("apps", value).apply()

    /** True: a call buzzes until it is answered or ends. False: a call buzzes [callBuzzCount] times. */
    var callUntilAnswered: Boolean
        get() = prefs.getBoolean("callUntilAnswered", true)
        set(value) = prefs.edit().putBoolean("callUntilAnswered", value).apply()

    /** How many times the band buzzes for a call when [callUntilAnswered] is off. */
    var callBuzzCount: Int
        get() = prefs.getInt("callBuzzCount", 2).coerceIn(1, MAX_BUZZ_COUNT)
        set(value) = prefs.edit().putInt("callBuzzCount", value.coerceIn(1, MAX_BUZZ_COUNT)).apply()

    /** How many times the band buzzes for an app notification and for a test. See [callUntilAnswered] for a call. */
    var buzzCount: Int
        get() = prefs.getInt("buzzCount", 2).coerceIn(1, MAX_BUZZ_COUNT)
        set(value) = prefs.edit().putInt("buzzCount", value.coerceIn(1, MAX_BUZZ_COUNT)).apply()

    /**
     * The seconds that an app notification waits before it buzzes, or 0 for no wait. A notification that goes
     * away in this time does not buzz, for example a message that the user reads on a computer.
     */
    var waitSeconds: Int
        get() = prefs.getInt("waitSeconds", 0).coerceIn(0, MAX_WAIT_SECONDS)
        set(value) = prefs.edit().putInt("waitSeconds", value.coerceIn(0, MAX_WAIT_SECONDS)).apply()

    /** The rhythm of the buzzes, for calls, app notifications and tests. */
    var pattern: Pattern
        get() = Pattern.entries.firstOrNull { it.name == prefs.getString("pattern", null) } ?: Pattern.STEADY
        set(value) = prefs.edit().putString("pattern", value.name).apply()

    /** True: calls and app notifications do not buzz from [silentStart] to [silentEnd]. */
    var silentTime: Boolean
        get() = prefs.getBoolean("silentTime", false)
        set(value) = prefs.edit().putBoolean("silentTime", value).apply()

    /** The start of the silent time, in minutes after midnight. */
    var silentStart: Int
        get() = prefs.getInt("silentStart", 23 * 60)
        set(value) = prefs.edit().putInt("silentStart", value).apply()

    /** The end of the silent time, in minutes after midnight. An end before the start is on the next day. */
    var silentEnd: Int
        get() = prefs.getInt("silentEnd", 8 * 60)
        set(value) = prefs.edit().putInt("silentEnd", value).apply()

    /** True: a call from a starred contact (a favorite in the contacts app) buzzes in the silent time too. */
    var silentVip: Boolean
        get() = prefs.getBoolean("silentVip", false)
        set(value) = prefs.edit().putBoolean("silentVip", value).apply()

    fun inSilentTime(): Boolean {
        if (!silentTime) return false
        val calendar = Calendar.getInstance()
        return isSilent(calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE), silentStart, silentEnd)
    }

    /** True: calls and app notifications do not buzz while the phone is in use. */
    var quietInUse: Boolean
        get() = prefs.getBoolean("quietInUse", false)
        set(value) = prefs.edit().putBoolean("quietInUse", value).apply()

    /** The screen is on and the phone is unlocked, so the user sees the notification on the phone. */
    private fun phoneInUse(): Boolean =
        app.getSystemService(PowerManager::class.java).isInteractive &&
            !app.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** True: calls and app notifications do not buzz while the phone is connected to a car. */
    var quietInCar: Boolean
        get() = prefs.getBoolean("quietInCar", false)
        set(value) = prefs.edit().putBoolean("quietInCar", value).apply()

    private val inCarState = MutableStateFlow(false)
    /** The phone is connected to Android Auto, so the screen of the car shows calls and notifications. */
    val inCar: StateFlow<Boolean> = inCarState

    init {
        // The Android Auto app reports the connection. Without that app, the type stays "not connected".
        CarConnection(app).type.observeForever { type ->
            val connected = type != CarConnection.CONNECTION_TYPE_NOT_CONNECTED
            if (connected != inCarState.value) note(if (connected) "Connected to a car" else "Disconnected from the car")
            inCarState.value = connected
        }
    }

    /** True: only calls from [contacts] make the band ring. False: every call does. */
    var onlyChosen: Boolean
        get() = prefs.getBoolean("onlyChosen", false)
        set(value) = prefs.edit().putBoolean("onlyChosen", value).apply()

    /** True: an incoming WhatsApp call, voice or video, makes the band ring. This needs notification access. */
    var whatsAppCalls: Boolean
        get() = prefs.getBoolean("whatsAppCalls", false)
        set(value) = prefs.edit().putBoolean("whatsAppCalls", value).apply()

    /** The people whose calls make the band ring when [onlyChosen] is on. */
    var contacts: List<Contact>
        get() = runCatching {
            val array = JSONArray(prefs.getString("contacts", "[]"))
            List(array.length()) { i -> array.getJSONObject(i).let { Contact(it.getString("name"), it.getString("number")) } }
        }.getOrDefault(emptyList())
        set(value) {
            val array = JSONArray()
            value.forEach { array.put(JSONObject().put("name", it.name).put("number", it.number)) }
            prefs.edit().putString("contacts", array.toString()).apply()
        }

    fun hasBluetoothPermission() = client.hasBluetoothPermission()
    fun bluetoothOn() = client.bluetoothOn()
    fun airName(): String? = runCatching { client.findBondedAir()?.name }.getOrNull()

    /** [vip]: the caller is a starred contact and [silentVip] is on, so the silent time does not apply. */
    fun onCallRinging(vip: Boolean = false) {
        if (callRinging) return
        if (muted) return note("Incoming call: no buzz, mute is on")
        if (inSilentTime()) {
            if (!vip) return note("Incoming call: no buzz, silent time")
            note("Incoming call from a VIP contact: the silent time does not apply")
        }
        // An incoming call turns the screen on, but a locked phone stays locked, so it does not count as in use.
        if (quietInUse && phoneInUse()) return note("Incoming call: no buzz, the phone is in use")
        if (quietInCar && inCar.value) return note("Incoming call: no buzz, the phone is connected to a car")
        note("Incoming call")
        callRinging = true
        attempts = 0
        callBuzzesLeft = if (callUntilAnswered) null else callBuzzCount
        awake.acquire(AWAKE_MAX_MS)
        if (client.busy) {
            // A test runs. End it; its result starts the ring of the call.
            client.stopRing()
        } else startCallRing()
    }

    fun onCallEnded() {
        if (!callRinging) return
        note("Call answered or ended")
        callRinging = false
        handler.removeCallbacks(retry)
        if (client.busy && ringIsCall) client.stopRing() else if (!client.busy) release()
    }

    /**
     * A new notification from a chosen app. [key] is the key of the notification. With [waitSeconds] on, the
     * buzz waits, and [onAppNotificationRemoved] cancels it.
     */
    fun onAppNotification(pkg: String, label: String, key: String) {
        if (muted) return note("Notification from $label: no buzz, mute is on")
        if (inSilentTime()) return note("Notification from $label: no buzz, silent time")
        if (quietInUse && phoneInUse()) return note("Notification from $label: no buzz, the phone is in use")
        if (quietInCar && inCar.value) return note("Notification from $label: no buzz, the phone is connected to a car")
        if (merged(pkg)) return note("Notification from $label: merged with the last buzz")
        val wait = waitSeconds
        if (wait == 0) return buzzForApp(pkg, label)
        // A new message in the same chat updates the notification. The first wait continues.
        if (key in waiting) return
        note("Notification from $label: wait $wait s")
        val fire = Runnable {
            waiting -= key
            buzzForApp(pkg, label)
        }
        waiting[key] = fire
        // The timer of the wait stops when the processor sleeps.
        awake.acquire(AWAKE_MAX_MS)
        handler.postDelayed(fire, wait * 1000L)
    }

    /** The notification with [key] went away. If it still waits, it does not buzz. */
    fun onAppNotificationRemoved(key: String, label: String) {
        val fire = waiting.remove(key) ?: return
        handler.removeCallbacks(fire)
        note("Notification from $label: no buzz, it went away in the wait")
        if (waiting.isEmpty() && !callRinging && !client.busy && !appRetryWaits) release()
    }

    /** The app had a buzz in the last [APP_MERGE_MS], so its notifications share that buzz. */
    private fun merged(pkg: String): Boolean {
        val last = lastAppBuzz[pkg] ?: return false
        return SystemClock.elapsedRealtime() - last < APP_MERGE_MS
    }

    private fun buzzForApp(pkg: String, label: String) {
        // Two chats of one app can wait at the same time. The second one shares the buzz of the first.
        if (merged(pkg)) return note("Notification from $label: merged with the last buzz")
        lastAppBuzz[pkg] = SystemClock.elapsedRealtime()
        if (callRinging || client.busy) return note("Notification from $label: skipped, the band is in use")
        note("Notification from $label")
        appAttempts = 0
        awake.acquire(AWAKE_MAX_MS)
        startAppBuzz()
    }

    private fun startAppBuzz() {
        appRetryWaits = false
        if (callRinging || client.busy) return
        appAttempts++
        ringIsCall = false
        ringIsApp = true
        busyState.value = true
        client.ring(gaps = pattern.gaps, maxMillis = APP_MAX_MS, pulses = buzzCount, done = ::onDone)
    }

    /** A buzz of [count] pulses, to feel the count and the pattern. The default is the buzz of an app notification. */
    fun test(count: Int = buzzCount) {
        if (client.busy) return
        note("Test buzz")
        ringIsCall = false
        busyState.value = true
        awake.acquire(AWAKE_MAX_MS)
        client.ring(gaps = pattern.gaps, maxMillis = APP_MAX_MS, pulses = count.coerceIn(1, MAX_BUZZ_COUNT), done = ::onDone)
    }

    fun stop() {
        note("Stop pressed")
        callRinging = false
        handler.removeCallbacks(retry)
        handler.removeCallbacks(appRetry)
        appRetryWaits = false
        waiting.values.forEach(handler::removeCallbacks)
        waiting.clear()
        client.stopRing()
    }

    private fun startCallRing() {
        if (!callRinging || client.busy) return
        attempts++
        ringIsCall = true
        busyState.value = true
        client.ring(gaps = pattern.gaps, maxMillis = RING_MAX_MS, pulses = callBuzzesLeft, done = ::onDone)
    }

    private fun onDone(result: RingResult) {
        busyState.value = false
        note(if (result.ok) result.message else "Failed (${result.code}): ${result.message}")
        val wasCall = ringIsCall
        ringIsCall = false
        val wasApp = ringIsApp
        ringIsApp = false
        // A ring that ran to its time limit is complete. A failed ring, or a test that the call cut short, is not.
        if (wasCall && result.ok) callRinging = false
        // With a buzz count, a retry after a failure plays only the buzzes that are left.
        if (wasCall) callBuzzesLeft = callBuzzesLeft?.let { it - result.pulses }
        if (callBuzzesLeft?.let { it <= 0 } == true) callRinging = false
        if (callRinging && attempts < MAX_ATTEMPTS && result.code !in PERMANENT) {
            handler.postDelayed(retry, if (wasCall) RETRY_MS else 0)
        } else if (wasApp && !callRinging && !result.ok && result.pulses == 0 && appAttempts < APP_ATTEMPTS && result.code !in PERMANENT) {
            // The band did not answer, often because Google Health used it. One more try.
            appRetryWaits = true
            handler.postDelayed(appRetry, APP_RETRY_MS)
        } else {
            callRinging = false
            // A notification that waits for its buzz still needs the processor.
            if (waiting.isEmpty()) release()
        }
    }

    private fun release() {
        if (awake.isHeld) awake.release()
    }

    fun note(line: String) {
        Log.i(TAG, line)
        val stamped = "${SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())}  $line"
        logState.value = (logState.value + stamped).takeLast(LOG_LINES)
    }

    companion object {
        /** [now], [start] and [end] are minutes after midnight. The end itself is not silent. */
        fun isSilent(now: Int, start: Int, end: Int): Boolean = when {
            start == end -> false
            start < end -> now in start until end
            else -> now >= start || now < end
        }

        const val TAG = "FitBuzz"
        const val RING_MAX_MS = 45_000L
        const val RETRY_MS = 1_500L
        const val MAX_ATTEMPTS = 4
        const val AWAKE_MAX_MS = 150_000L
        const val LOG_LINES = 200
        const val APP_MAX_MS = 40_000L
        const val MAX_BUZZ_COUNT = 10
        const val MAX_WAIT_SECONDS = 10
        const val APP_MERGE_MS = 10_000L
        const val APP_RETRY_MS = 3_000L
        const val APP_ATTEMPTS = 2
        /** A retry cannot fix these. */
        val PERMANENT = setOf("BLUETOOTH_PERMISSION", "BLUETOOTH_OFF", "AIR_NOT_FOUND", "NATIVE_UNAVAILABLE")
    }
}
