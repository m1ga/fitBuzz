package de.miga.fitbuzz.band

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.fitbit.goldengate.bindings.coap.CoapEndpoint
import com.fitbit.goldengate.bindings.coap.data.Method
import com.fitbit.goldengate.bindings.coap.data.OutgoingRequestBuilder
import com.fitbit.goldengate.bindings.dtls.DtlsProtocolStatus.TlsProtocolState.TLS_STATE_ERROR
import com.fitbit.goldengate.bindings.dtls.DtlsProtocolStatus.TlsProtocolState.TLS_STATE_SESSION
import com.fitbit.goldengate.bindings.dtls.TlsKeyResolver
import com.fitbit.goldengate.bindings.io.RxSource
import com.fitbit.goldengate.bindings.io.TxSink
import com.fitbit.goldengate.bindings.node.BluetoothAddressNodeKey
import com.fitbit.goldengate.bindings.node.NodeKey
import com.fitbit.goldengate.bindings.stack.DtlsSocketNetifGattlink
import com.fitbit.goldengate.bindings.stack.Stack
import com.fitbit.goldengate.bindings.stack.StackEvent
import dev.airpulse.fitbit_air.AirBluetoothService
import dev.airpulse.fitbit_air.AirChannelActivity
import dev.airpulse.fitbit_air.AirCommandFailure
import dev.airpulse.fitbit_air.AirHapticSettings
import dev.airpulse.fitbit_air.AirSessionCallbacks
import dev.airpulse.fitbit_air.AirTxQueue
import dev.airpulse.fitbit_air.BundledNativeLoader
import io.reactivex.Single
import io.reactivex.disposables.CompositeDisposable
import java.util.UUID
import java.util.concurrent.TimeUnit

/** What one ring did. [code] is null on success. */
data class RingResult(val ok: Boolean, val pulses: Int, val code: String?, val message: String)

/**
 * Makes a paired Fitbit Air vibrate, without Flutter.
 *
 * This is a port of the ring operation of `FitbitAirPlugin.kt` from the MIT-licensed fitbit-air library
 * (github.com/ThoreKoritzius/fitbit-air). The steps and the timings are the library's:
 * 1. Connect to the band and subscribe to its tracker channel.
 * 2. Wait until the traffic of Google Health on that channel is quiet.
 * 3. Open a secure Golden Gate session.
 * 4. Post the haptic strength to `/settings` once per pulse.
 * 5. Hand the channel back to Google Health and disconnect.
 *
 * Call every function on the main thread. The result arrives on the main thread.
 */
@SuppressLint("MissingPermission")
class AirClient(context: Context, private val log: (String) -> Unit = {}) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var txCharacteristic: BluetoothGattCharacteristic? = null
    private var txSink: TxSink? = null
    private var rxSource: RxSource? = null
    private var stack: Stack? = null
    private var endpoint: CoapEndpoint? = null
    private val gattCallbacks = AirSessionCallbacks({ gatt }, onServiceDied = ::bluetoothServiceDied) { action -> handler.post { action() } }
    private val sessionCallbacks = AirSessionCallbacks({ endpoint }, onServiceDied = ::bluetoothServiceDied) { action -> handler.post { action() } }
    private val disposables = CompositeDisposable()
    private val txQueue = AirTxQueue()
    private var sessionStarted = false
    private var timeout: Runnable? = null
    private var pending: ((RingResult) -> Unit)? = null
    private var ring: Ring? = null
    private var handoff: Handoff? = null
    private var linkBoosted = false
    private var handshakeAttempts = 0
    private var handshakeDeadline: Runnable? = null
    private var channelActivity: AirChannelActivity? = null
    private var holdTick: Runnable? = null
    private var startedAt = 0L
    /** The packet size of the Bluetooth link as Android reported it; 0 until known. */
    private var linkMtu = 0
    /** Subscribes to the tracker channel after the packet size request, once. */
    private var afterMtu: Runnable? = null
    /** Packets that the band sent since the ring started, for any app. */
    private var rxPackets = 0
    private var silenceCheck: Runnable? = null
    /** The ring ends because the link is dead, so there is nothing to hand back to Google Health. */
    private var linkDead = false
    private val release = LinkRelease()
    private var releaseReceiver: BroadcastReceiver? = null
    private val releaseWatchEnd = Runnable { stopReleaseWatch() }
    /** Connects when the release of a dead link ends. */
    private var connectWait: Runnable? = null
    @Volatile private var stopRequested = false
    @Volatile private var pulsesPlayed = 0

    private class Ring(val intensity: Int?, val gaps: List<Long>, val maxMillis: Long, val pulses: Int?)

    /** A ring runs or hands the channel back. */
    val busy: Boolean get() = pending != null

    fun hasBluetoothPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun bluetoothOn(): Boolean =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled == true

    /** The Fitbit Air that Google Health paired with this phone, or null. */
    fun findBondedAir(): BluetoothDevice? {
        if (!hasBluetoothPermission()) return null
        val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter?.bondedDevices?.firstOrNull {
            it.name?.contains("Fitbit Air", ignoreCase = true) == true
        }
    }

    /**
     * Pulses the band until [stopRing], [maxMillis] or [pulses] pulses. [gaps] is the rhythm: the time in
     * milliseconds after each pulse, repeated from the start when it ends. `[450, 1500]` gives pairs.
     * [intensity] is 2 (low), 3 (high) or null for the strength that the wearer set.
     */
    fun ring(
        intensity: Int? = null,
        gaps: List<Long> = listOf(700L),
        maxMillis: Long = 45_000,
        pulses: Int? = null,
        done: (RingResult) -> Unit,
    ) {
        require(intensity == null || intensity == 2 || intensity == 3) { "Haptic intensity must be 2 (low) or 3 (high)." }
        require(gaps.isNotEmpty() && gaps.all { it in MIN_RING_GAP_MS..5_000L }) { "Pulses must be $MIN_RING_GAP_MS-5000 ms apart." }
        require(maxMillis in 1_000L..300_000L) { "A ring must last 1-300 seconds." }
        require(pulses == null || pulses in 1..100) { "A ring is 1-100 pulses, or unbounded." }
        fun refuse(code: String, message: String) = done(RingResult(false, 0, code, message))
        if (pending != null) return refuse("BUSY", "A Fitbit Air operation is already running.")
        if (!hasBluetoothPermission()) return refuse("BLUETOOTH_PERMISSION", "Nearby devices permission is required.")
        if (!bluetoothOn()) return refuse("BLUETOOTH_OFF", "Bluetooth is off.")
        val device = findBondedAir()
            ?: return refuse("AIR_NOT_FOUND", "No bonded Fitbit Air found. Pair it in Google Health first.")
        val operation = Ring(intensity, gaps.toList(), maxMillis, pulses)
        pending = done
        ring = operation
        stopRequested = false
        pulsesPlayed = 0
        sessionStarted = false
        handshakeAttempts = 0
        rxPackets = 0
        linkDead = false
        startedAt = SystemClock.elapsedRealtime()
        val deadline = Runnable { finishError("TIMEOUT", "Fitbit Air operation timed out.") }
        timeout = deadline
        // A ring holds the session for as long as it pulses, by design.
        handler.postDelayed(deadline, maxMillis + OPERATION_TIMEOUT_MS)
        if (release.remaining(startedAt) > 0) note("waiting until Android closes the old link")
        val wait = object : Runnable {
            override fun run() {
                if (connectWait !== this) return
                handler.removeCallbacks(this)
                val left = release.remaining(SystemClock.elapsedRealtime())
                if (left > 0) {
                    handler.postDelayed(this, left)
                    return
                }
                connectWait = null
                connect(device)
            }
        }
        connectWait = wait
        wait.run()
    }

    private fun connect(device: BluetoothDevice) {
        note("connecting")
        val connection = try {
            device.connectGatt(appContext, false, callbackFor(device), BluetoothDevice.TRANSPORT_LE)
        } catch (error: Exception) {
            finishError("GATT_CONNECT", error.message ?: "Could not start Bluetooth connection.")
            return
        }
        if (connection == null) finishError("GATT_CONNECT", "Android did not create a Bluetooth connection.")
        else gatt = connection
    }

    /** Ends the ring. Safe to call at any time. */
    fun stopRing() {
        if (pending == null || handoff != null) return
        stopRequested = true
        // Before the first pulse there is nothing to wait for. With no session, nothing was taken from Google Health.
        if (!sessionStarted) finishSuccess()
    }

    private fun callbackFor(device: BluetoothDevice) = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = gattCallbacks.dispatch(g) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                finishError("GATT_CONNECT", "Bluetooth connection failed (status $status).")
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                note("connected")
                if (!g.discoverServices()) finishError("GATT_DISCOVERY", "Android did not start service discovery.")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                finishError("GATT_DISCONNECTED", "Air disconnected before the operation finished.")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = gattCallbacks.dispatch(g) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                finishError("GATT_DISCOVERY", "Could not discover Air services (status $status).")
                return@dispatch
            }
            val rx = g.getService(TRACKER_SERVICE)?.getCharacteristic(TRACKER_RX)
            val cccd = rx?.getDescriptor(CCCD)
            if (rx == null || cccd == null || !g.setCharacteristicNotification(rx, true)) {
                finishError("TRACKER_CHANNEL", "Air tracker channel is unavailable.")
                return@dispatch
            }
            // Android runs one Bluetooth request at a time: subscribe when the packet size request answers,
            // or after MTU_WAIT_MS without an answer.
            val subscribe = Runnable {
                afterMtu = null
                if (g !== gatt) return@Runnable
                // The timer of MTU_WAIT_MS runs this outside the callback dispatcher, so it guards itself.
                AirBluetoothService.guard(::bluetoothServiceDied) {
                    val accepted = if (Build.VERSION.SDK_INT >= 33) {
                        g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
                    } else {
                        @Suppress("DEPRECATION")
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        g.writeDescriptor(cccd)
                    }
                    if (!accepted) finishError("SUBSCRIBE", "Could not subscribe to the tracker channel.")
                }
            }
            afterMtu = subscribe
            if (g.requestMtu(MTU_WANTED)) handler.postDelayed(subscribe, MTU_WAIT_MS) else subscribe.run()
        }

        /**
         * Without the packet size, Golden Gate writes 20 bytes at a time. Its handshake reply then needs
         * several Bluetooth writes, and Google Health, which sends one, answers the band first.
         */
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = gattCallbacks.dispatch(g) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                linkMtu = mtu
                note("packet size $mtu")
                applyMtu(stack)
            }
            afterMtu?.let { handler.removeCallbacks(it); it.run() }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) = gattCallbacks.dispatch(g) {
            if (descriptor.uuid != CCCD) return@dispatch
            if (status != BluetoothGatt.GATT_SUCCESS) {
                finishError("SUBSCRIBE", "Tracker channel subscription failed (status $status).")
            } else {
                note("subscribed")
                holdWhileChannelBusy(g, device)
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            gattCallbacks.dispatch(g) { if (c.uuid == TRACKER_RX) received(value) }

        @Deprecated("Used below API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            val value = c.value?.copyOf() ?: byteArrayOf()
            gattCallbacks.dispatch(g) { if (c.uuid == TRACKER_RX) received(value) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = gattCallbacks.dispatch(g) {
            if (!txQueue.written(g)) return@dispatch
            if (status != BluetoothGatt.GATT_SUCCESS) finishError("TX", "Tracker channel write failed (status $status).")
            else writeNextPacket(g)
        }
    }

    private fun received(value: ByteArray) {
        rxPackets++
        channelActivity?.record(SystemClock.elapsedRealtime(), value.size)
        rxSource?.receiveData(value)?.subscribe({}, { finishError("RX", it.message ?: "Receive failed.") })
    }

    /**
     * Waits while Google Health syncs over the shared tracker channel. A session that starts during a sync
     * makes that sync fail. The wait has a limit, see [AirChannelActivity].
     */
    private fun holdWhileChannelBusy(activeGatt: BluetoothGatt, device: BluetoothDevice) {
        val activity = AirChannelActivity()
        activity.begin(SystemClock.elapsedRealtime())
        channelActivity = activity
        val tick = object : Runnable {
            override fun run() {
                if (channelActivity !== activity || activeGatt !== gatt) return
                val now = SystemClock.elapsedRealtime()
                if (activity.decide(now) == AirChannelActivity.Decision.WAIT) {
                    handler.postDelayed(this, HOLD_TICK_MS)
                    return
                }
                channelActivity = null
                holdTick = null
                note("channel quiet (${activity.outcome(now)}, ${activity.observedBytes} bytes heard)")
                startGoldengate(activeGatt, device)
            }
        }
        holdTick = tick
        handler.postDelayed(tick, HOLD_TICK_MS)
    }

    private fun startGoldengate(activeGatt: BluetoothGatt, device: BluetoothDevice) {
        if (activeGatt !== gatt || txSink != null) return
        try {
            val service = activeGatt.getService(TRACKER_SERVICE)
            val tx = service?.getCharacteristic(TRACKER_TX)
            val rx = service?.getCharacteristic(TRACKER_RX)
            if (tx == null || rx == null) {
                finishError("TRACKER_CHANNEL", "Air tracker channel characteristics are missing.")
                return
            }
            txCharacteristic = tx
            BundledNativeLoader.initialize()
            val sink = TxSink()
            txSink = sink
            val source = RxSource()
            rxSource = source
            disposables.add(sink.dataObservable.subscribe({ data ->
                gattCallbacks.dispatch(activeGatt) {
                    if (txSink !== sink) return@dispatch
                    txQueue.add(data)
                    writeNextPacket(activeGatt)
                }
            }, { error -> gattCallbacks.dispatch(activeGatt) {
                finishError("GOLDENGATE_TX", error.message ?: "Transport send failed.")
            } }))
            val newStack = Stack(BluetoothAddressNodeKey(device.address), sink.thisPointer, source.thisPointer, DtlsSocketNetifGattlink(), false)
            stack = newStack
            val coap = CoapEndpoint()
            endpoint = coap
            coap.attach(newStack)
            disposables.add(newStack.dtlsEventObservable.subscribe({ state ->
                Log.d(TAG, "session DTLS ${state.state} error=${state.lastError}")
                if (state.state == TLS_STATE_ERROR && state.lastError == LOST_HANDSHAKE_RACE) {
                    // Google Health answered the Air's handshake too; both stall.
                    // Retry soon instead of waiting for the full stall deadline.
                    sessionCallbacks.dispatch(coap) { expediteHandshakeRetry(activeGatt, device, coap) }
                }
                // After Google Health used the Air, the Air first offers the key of Google Health (error -10601)
                // and then resets the link. Do not start a new attempt at that error: its session can open
                // and then die in that reset, and the ring fails with AIR_NO_REPLY.
                sessionCallbacks.dispatch(coap) {
                    if (state.state == TLS_STATE_SESSION && !sessionStarted) {
                        sessionStarted = true
                        handshakeDeadline?.let(handler::removeCallbacks)
                        handshakeDeadline = null
                        note("secure session open")
                        runRing(coap, activeGatt, device)
                    }
                }
            }, { error -> finishSessionError(coap, "DTLS", error.message ?: "Secure transport failed.") }))
            disposables.add(newStack.stackEventObservable.subscribe({ event ->
                // A reset of the link by the Air ends the open session. Before the first pulse, do not wait
                // for the time limit of the unanswered read. A handshake that starts at the reset loses the
                // race against Google Health, so the new session starts after LOST_RACE_RETRY_MS.
                if (event is StackEvent.GattlinkSessionResent) sessionCallbacks.dispatch(coap) {
                    if (sessionStarted && pulsesPlayed == 0 && !stopRequested && handshakeDeadline == null &&
                        handshakeAttempts < MAX_HANDSHAKE_ATTEMPTS
                    ) {
                        note("the band reset the link")
                        val restart = Runnable {
                            handshakeDeadline = null
                            // A pulse in the meantime shows that the session is alive.
                            if (endpoint === coap && pulsesPlayed == 0 && !stopRequested) {
                                restartSession(activeGatt, device, "no pulse after the reset")
                            }
                        }
                        handshakeDeadline = restart
                        handler.postDelayed(restart, LOST_RACE_RETRY_MS)
                    }
                }
            }, { }))
            handshakeAttempts++
            val deadline = Runnable {
                if (endpoint === coap && !sessionStarted) retryHandshake(activeGatt, device)
            }
            handshakeDeadline = deadline
            handler.postDelayed(deadline, HANDSHAKE_RETRY_MS)
            note("handshake $handshakeAttempts")
            silenceCheck?.let(handler::removeCallbacks)
            silenceCheck = Runnable {
                silenceCheck = null
                if (endpoint === coap && !sessionStarted && rxPackets == 0) giveUpOnDeadLink(device)
            }.also { handler.postDelayed(it, SILENCE_MS) }
            newStack.start()
            applyMtu(newStack)
        } catch (error: UnsatisfiedLinkError) {
            // No bundled library for this device's ABI, or it failed to load.
            finishError("NATIVE_UNAVAILABLE", error.message ?: error.toString())
        } catch (error: Throwable) {
            finishError("GOLDENGATE", error.message ?: error.toString())
        }
    }

    /**
     * The band sent nothing at all, although Android shows it as connected. More handshakes on this link do
     * not help. Let go of the link, so that Android closes it. The next ring waits for that, see [LinkRelease].
     */
    private fun giveUpOnDeadLink(device: BluetoothDevice) {
        note("the band sends nothing; closing the link")
        linkDead = true
        release.begin(SystemClock.elapsedRealtime())
        // Before the disconnect, so that the report of Android is not missed.
        watchRelease(device.address)
        finishError(AirCommandFailure.NO_REPLY, "The Air sent nothing. The Bluetooth link is closed for a new start.")
    }

    /** Ends the release early when Android reports that the link to [address] is closed. */
    private fun watchRelease(address: String) {
        stopReleaseWatch()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (releaseReceiver !== this) return
                val closed = when (intent.action) {
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                        val device = if (Build.VERSION.SDK_INT >= 33) {
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        }
                        device?.address == address
                    }
                    else -> intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) == BluetoothAdapter.STATE_OFF
                }
                if (!closed) return
                stopReleaseWatch()
                Log.d(TAG, "Android closed the old link")
                release.disconnected(SystemClock.elapsedRealtime())
                connectWait?.run()
            }
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED).apply { addAction(BluetoothAdapter.ACTION_STATE_CHANGED) }
        try {
            // Exported, because the Bluetooth service of Android sends this and is not the system process.
            if (Build.VERSION.SDK_INT >= 33) appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            else appContext.registerReceiver(receiver, filter)
        } catch (error: RuntimeException) {
            // The release then ends at its time limit.
            Log.w(TAG, "Could not watch the link: ${error.message}")
            return
        }
        releaseReceiver = receiver
        handler.postDelayed(releaseWatchEnd, LinkRelease.MAX_MS)
    }

    private fun stopReleaseWatch() {
        handler.removeCallbacks(releaseWatchEnd)
        releaseReceiver?.let { runCatching { appContext.unregisterReceiver(it) } }
        releaseReceiver = null
    }

    private fun expediteHandshakeRetry(activeGatt: BluetoothGatt, device: BluetoothDevice, coap: CoapEndpoint) {
        if (sessionStarted || endpoint !== coap) return
        handshakeDeadline?.let(handler::removeCallbacks)
        val retry = Runnable {
            if (endpoint === coap && !sessionStarted) retryHandshake(activeGatt, device)
        }
        handshakeDeadline = retry
        handler.postDelayed(retry, LOST_RACE_RETRY_MS)
    }

    /**
     * A handshake normally completes within ~2 s. When Google Health answers the Air's handshake at the
     * same time, neither may win and ours stalls. No device command has been sent yet, so a fresh attempt is safe.
     */
    private fun retryHandshake(activeGatt: BluetoothGatt, device: BluetoothDevice) {
        handshakeDeadline = null
        if (handshakeAttempts >= MAX_HANDSHAKE_ATTEMPTS) {
            finishError("HANDSHAKE_TIMEOUT", "The Air did not complete a secure session; Google Health may be using it.")
            return
        }
        note("handshake stalled; retrying")
        try {
            disposeSession()
        } catch (error: Exception) {
            finishError("GOLDENGATE", "Could not reset the secure session.")
            return
        }
        startGoldengate(activeGatt, device)
    }

    /**
     * The session opened, but the Air does not answer in it. This occurs after Google Health used the Air.
     * Opens a new session on the same Bluetooth link, which is faster than a new ring: the link stays
     * connected and subscribed. Returns false when no handshake attempt is left.
     */
    private fun restartSession(activeGatt: BluetoothGatt, device: BluetoothDevice, reason: String): Boolean {
        if (pending == null || handoff != null || activeGatt !== gatt) return false
        if (handshakeAttempts >= MAX_HANDSHAKE_ATTEMPTS) return false
        note("$reason; new session")
        handshakeDeadline?.let(handler::removeCallbacks)
        handshakeDeadline = null
        sessionStarted = false
        try {
            disposeSession()
        } catch (error: Exception) {
            finishError("GOLDENGATE", "Could not reset the secure session.")
            return true
        }
        startGoldengate(activeGatt, device)
        return true
    }

    private fun applyMtu(target: Stack?) {
        if (target != null && linkMtu > DEFAULT_MTU) runCatching { target.updateMtu(linkMtu) }
    }

    /** Releases the native session but keeps the GATT connection. */
    private fun disposeSession() {
        disposables.clear()
        endpoint?.close(); endpoint = null
        stack?.close(); stack = null
        rxSource?.close(); rxSource = null
        txSink?.close(); txSink = null
        txQueue.clear()
    }

    private fun readIntensity(coap: CoapEndpoint, timeoutMillis: Long = REPLY_TIMEOUT_MS): Single<Int> {
        val probe = OutgoingRequestBuilder("/settings", Method.PUT)
            .expectSuccess(false).forceNonBlockwise(true)
            .body(byteArrayOf(0x0a, 0x01, 0x01)).build()
        return coap.responseFor(probe).timeout(timeoutMillis, TimeUnit.MILLISECONDS).flatMap { response ->
            response.body.asData().map { body ->
                if (response.responseCode.responseClass.toInt() != 2 ||
                    !(body.contentEquals(byteArrayOf(10, 4, 10, 2, 8, 2)) ||
                        body.contentEquals(byteArrayOf(10, 4, 10, 2, 8, 3)))
                ) throw AirCommandFailure.Answered("Air returned an unsupported haptic setting.")
                body.last().toInt()
            }
        }
    }

    private fun postSettings(coap: CoapEndpoint, body: ByteArray): Single<Boolean> {
        val request = OutgoingRequestBuilder("/settings", Method.POST)
            .expectSuccess(false).forceNonBlockwise(true).maxResendCount(0)
            .body(body).build()
        return coap.responseFor(request).timeout(3, TimeUnit.SECONDS).map { response ->
            if (response.responseCode.responseClass.toInt() != 2) throw AirCommandFailure.Answered("Air rejected haptic setting change.")
            true
        }
    }

    /**
     * Repeated pulses at one strength, inside a single secure session.
     *
     * Every pulse posts `[alternate, target]`: the Air supersedes the first change and plays the second, so
     * each pulse has the same strength and leaves `target` in place.
     *
     * A dropped pulse does not end the ring. [MAX_RING_DROPS_IN_A_ROW] dropped in a row do, as the session is
     * then gone. The wearer's strength is restored on every path that still has a link.
     *
     * The first read is the test of the session. Without an answer, [restartSession] opens a new session.
     */
    private fun runRing(coap: CoapEndpoint, activeGatt: BluetoothGatt, device: BluetoothDevice) {
        val operation = ring ?: return finishSessionError(coap, "INTERNAL", "No ring was selected.")
        val until = SystemClock.elapsedRealtime() + operation.maxMillis
        var sent = 0
        var pulses = 0
        var dropsInARow = 0
        var lastSentAt = 0L
        fun ringing() = !stopRequested && SystemClock.elapsedRealtime() < until &&
            (operation.pulses == null || sent < operation.pulses)
        // The Air normally answers in about 0.3 seconds. While a handshake attempt is left, a short limit
        // gives the new session an early start.
        val firstReply = if (handshakeAttempts < MAX_HANDSHAKE_ATTEMPTS) FIRST_REPLY_TIMEOUT_MS else REPLY_TIMEOUT_MS
        disposables.add(readIntensity(coap, firstReply).flatMap { original ->
            // Boost only once the Air answers in our session: on a fast link Google Health tends to answer
            // the Air's handshake first and both stall. closeTransport() restores low power.
            sessionCallbacks.dispatch(coap) {
                if (!linkBoosted) {
                    linkBoosted = gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) == true
                }
            }
            val target = operation.intensity ?: original
            val body = AirHapticSettings.tap(target)
            fun pulse(): Single<Int> = Single.defer {
                // Checked here, not only after the gap: a stop that lands while a pulse is being
                // prepared must not still buzz the wrist after the call is over.
                if (!ringing()) return@defer Single.just(pulses)
                sent++
                val sentAt = SystemClock.elapsedRealtime()
                lastSentAt = sentAt
                postSettings(coap, body).map {
                    pulses++
                    pulsesPlayed = pulses
                    dropsInARow = 0
                    if (pulses == 1) handler.post { note("first pulse") }
                    Log.d(TAG, "ring pulse $pulses rtt=${SystemClock.elapsedRealtime() - sentAt}ms")
                    pulses
                }.onErrorResumeNext { error: Throwable ->
                    Log.w(TAG, "ring pulse dropped after ${SystemClock.elapsedRealtime() - sentAt}ms: ${error.message}")
                    // One dropped pulse is skipped. Several in a row mean the session is gone.
                    if (++dropsInARow >= MAX_RING_DROPS_IN_A_ROW) Single.error(error) else Single.just(pulses)
                }
            }
                .flatMap { count ->
                    if (!ringing()) Single.just(count)
                    // The gap counts from the moment the last pulse was sent, so the answer time of the band does not add to it.
                    else Single.timer(
                        (operation.gaps[(sent - 1).coerceAtLeast(0) % operation.gaps.size] - (SystemClock.elapsedRealtime() - lastSentAt)).coerceAtLeast(0L),
                        TimeUnit.MILLISECONDS,
                    )
                        .flatMap { if (ringing()) pulse() else Single.just(pulses) }
                }
            // The last pulse left `target` behind; put the wearer's own strength back.
            val restore: Single<Boolean> = if (target == original) Single.just(true)
                else postSettings(coap, AirHapticSettings.write(original)).retry(2)
                    .flatMap { readIntensity(coap) }
                    .map { it == original }
                    .onErrorReturnItem(false)
            pulse().flatMap { restore }
                // Ended by failure: still try to restore before reporting it.
                .onErrorResumeNext { error: Throwable -> restore.flatMap { Single.error<Boolean>(error) } }
        }.subscribe({
            sessionCallbacks.dispatch(coap) { finishSuccess() }
        }, { error ->
            // Silence from the Air is temporary (AIR_NO_REPLY before any pulse, else HAPTIC_UNCONFIRMED);
            // only an unexpected answer is RING_FAILED.
            val code = AirCommandFailure.code(error, sent > 0, answeredCode = "RING_FAILED")
            sessionCallbacks.dispatch(coap) {
                // With a deadline set, the new session after a reset of the link is already planned.
                val restarted = code == AirCommandFailure.NO_REPLY && !stopRequested &&
                    (handshakeDeadline != null || restartSession(activeGatt, device, "no reply in the session"))
                if (!restarted) finishError(code, error.message ?: "Could not ring the Air.")
            }
        }))
    }

    /**
     * The Bluetooth service of Android died during a ring. End the ring, because every Bluetooth call now
     * throws. Without this, the exception stops the app.
     */
    private fun bluetoothServiceDied(error: Throwable) {
        Log.w(TAG, "Bluetooth service stopped: ${error.javaClass.simpleName}")
        finishError("GATT_DISCONNECTED", "The Bluetooth service of Android stopped.")
    }

    /** The retry timers call this outside the callback dispatcher, so it guards itself. */
    private fun writeNextPacket(activeGatt: BluetoothGatt?) = AirBluetoothService.guard({ error ->
        handler.post { if (gatt === activeGatt) bluetoothServiceDied(error) }
    }) { writePacket(activeGatt) }

    private fun writePacket(activeGatt: BluetoothGatt?) {
        if (activeGatt == null) return
        val characteristic = txCharacteristic ?: return
        val packet = txQueue.next(activeGatt) ?: return
        // Android's immediate answer; below API 33 only accepted or not (-1).
        val status = if (Build.VERSION.SDK_INT >= 33) {
            activeGatt.writeCharacteristic(characteristic, packet, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        } else {
            @Suppress("DEPRECATION") characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION") characteristic.value = packet
            @Suppress("DEPRECATION") if (activeGatt.writeCharacteristic(characteristic)) BluetoothGatt.GATT_SUCCESS else -1
        }
        if (status == BluetoothGatt.GATT_SUCCESS) return
        // Declined before anything reached the Air. Busy (or unknown below API 33): try again shortly.
        // Any other refusal will not pass on retry: fail now.
        val retry = txQueue.declined(activeGatt, packet)
        Log.d(TAG, "tx declined status=$status retry=$retry")
        if (status != -1 && status != WRITE_BUSY) {
            handler.post { if (gatt === activeGatt) finishError("TX", "Android rejected the tracker channel write (status $status).") }
            return
        }
        if (retry) handler.postDelayed({ if (gatt === activeGatt) writeNextPacket(activeGatt) }, AirTxQueue.DECLINED_RETRY_MILLIS)
    }

    private fun finishSessionError(coap: CoapEndpoint, code: String, message: String) {
        sessionCallbacks.dispatch(coap) { finishError(code, message) }
    }

    private fun finishSuccess() {
        val reply = pending ?: return
        if (handoff != null) return
        val result = RingResult(true, pulsesPlayed, null, "Buzzed $pulsesPlayed time${if (pulsesPlayed == 1) "" else "s"}.")
        handOffTrackerChannel {
            pending = null
            reply(result)
        }
    }

    private fun finishError(code: String, message: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { finishError(code, message) }
            return
        }
        val reply = pending ?: return
        handoff?.let { active ->
            // The link failed or the handoff errored: release now.
            completeHandoff(active, "link_lost")
            return
        }
        val result = RingResult(false, pulsesPlayed, code, message)
        val report = {
            pending = null
            reply(result)
        }
        if (code.startsWith("GATT_") || linkDead) {
            closeTransport()
            report()
        } else {
            handOffTrackerChannel(report)
        }
    }

    /**
     * Returns the tracker channel to Google Health before releasing the link.
     *
     * The Air has one Gattlink/DTLS channel, shared by every client on the same BLE link. Our session leaves
     * Google Health's Gattlink out of sync. A fresh Gattlink reset makes the Air offer its normal identity,
     * which this client cannot resolve; the Air then resets the link for every client. Google Health obeys
     * that reset, so we go silent at that point and let it complete the handshake alone.
     */
    private fun handOffTrackerChannel(done: () -> Unit) {
        val activeGatt = gatt
        val device = activeGatt?.device
        if (activeGatt == null || device == null || stack == null || txCharacteristic == null) {
            closeTransport()
            done()
            return
        }
        val active = Handoff(done)
        handoff = active
        timeout?.let(handler::removeCallbacks)
        timeout = null
        val deadline = Runnable { completeHandoff(active, "deadline") }
        active.deadline = deadline
        handler.postDelayed(deadline, HANDOFF_TIMEOUT_MS)
        try {
            disposeSession()
            val sink = TxSink()
            txSink = sink
            val source = RxSource()
            rxSource = source
            disposables.add(sink.dataObservable.subscribe({ data ->
                // Checked on the native loop thread, so nothing queued after the Air's reset can reach the tracker.
                if (active.muted) return@subscribe
                gattCallbacks.dispatch(activeGatt) {
                    if (handoff !== active || txSink !== sink || active.muted) return@dispatch
                    txQueue.add(data)
                    writeNextPacket(activeGatt)
                }
            }, { handler.post { completeHandoff(active, "failed") } }))
            val kick = Stack(BluetoothAddressNodeKey(device.address), sink.thisPointer, source.thisPointer, DtlsSocketNetifGattlink(), false, RefusingTlsKeyResolver)
            stack = kick
            disposables.add(kick.stackEventObservable.subscribe({ event ->
                // The Air reset the link after the refused handshake. Go silent before replying so
                // Google Health alone resynchronizes.
                if (event is StackEvent.GattlinkSessionResent) {
                    active.muted = true
                    handler.post { completeHandoff(active, "reset_observed") }
                }
            }, { }))
            kick.start()
            applyMtu(kick)
        } catch (error: Throwable) {
            completeHandoff(active, "failed")
        }
    }

    private fun completeHandoff(active: Handoff, outcome: String) {
        if (handoff !== active) return
        note("channel handed back to Google Health ($outcome)")
        active.muted = true
        active.deadline?.let(handler::removeCallbacks)
        handoff = null
        closeTransport()
        active.done()
    }

    /** Refuses every identity, so the Air's next handshake fails and it resets the link. */
    private object RefusingTlsKeyResolver : TlsKeyResolver() {
        override fun resolveKey(nodeKey: NodeKey<*>, keyId: ByteArray): ByteArray? = null
    }

    private class Handoff(val done: () -> Unit) {
        @Volatile var muted = false
        var deadline: Runnable? = null
    }

    private fun closeTransport() {
        handoff?.let { active ->
            handoff = null
            active.muted = true
            active.deadline?.let(handler::removeCallbacks)
        }
        val closingGatt = gatt
        gatt = null
        val closingEndpoint = endpoint
        endpoint = null
        timeout?.let(handler::removeCallbacks)
        timeout = null
        handshakeDeadline?.let(handler::removeCallbacks)
        handshakeDeadline = null
        silenceCheck?.let(handler::removeCallbacks)
        silenceCheck = null
        connectWait?.let(handler::removeCallbacks)
        connectWait = null
        holdTick?.let(handler::removeCallbacks)
        holdTick = null
        afterMtu?.let(handler::removeCallbacks)
        afterMtu = null
        linkMtu = 0
        channelActivity = null
        ring = null
        runCatching { disposables.clear() }
        runCatching { closingEndpoint?.close() }
        runCatching { stack?.close() }; stack = null
        runCatching { rxSource?.close() }; rxSource = null
        runCatching { txSink?.close() }; txSink = null
        txCharacteristic = null
        txQueue.reset()
        if (closingGatt != null) {
            if (linkBoosted) runCatching { closingGatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER) }
            runCatching { closingGatt.disconnect() }
            runCatching { closingGatt.close() }
        }
        linkBoosted = false
    }

    private fun note(step: String) {
        val line = "$step (${SystemClock.elapsedRealtime() - startedAt} ms)"
        Log.d(TAG, line)
        log(line)
    }

    private companion object {
        const val TAG = "FitBuzz"
        /** BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY (API 33). */
        const val WRITE_BUSY = 201
        const val OPERATION_TIMEOUT_MS = 45_000L
        /** Below this, pulses merge into one longer buzz rather than repeating. */
        const val MIN_RING_GAP_MS = 250L
        /** Dropped pulses in a row after which the session counts as gone. */
        const val MAX_RING_DROPS_IN_A_ROW = 3
        const val HANDOFF_TIMEOUT_MS = 10_000L
        const val HANDSHAKE_RETRY_MS = 6_000L
        /** A band that works sends its first packet in about one second. */
        const val SILENCE_MS = 3_000L
        const val HOLD_TICK_MS = 100L
        const val LOST_RACE_RETRY_MS = 1_000L
        const val REPLY_TIMEOUT_MS = 3_000L
        /** The time limit of the first read in a session, while a handshake attempt is left. */
        const val FIRST_REPLY_TIMEOUT_MS = 1_500L
        /** DTLS error observed when Google Health answered the same handshake. */
        const val LOST_HANDSHAKE_RACE = -1
        const val MAX_HANDSHAKE_ATTEMPTS = 5
        /** Android 14 and later always ask for 517, whatever is passed. */
        const val MTU_WANTED = 517
        const val DEFAULT_MTU = 23
        const val MTU_WAIT_MS = 1_500L
        val TRACKER_SERVICE: UUID = UUID.fromString("abbaff00-e56a-484c-b832-8b17cf6cbfe8")
        val TRACKER_TX: UUID = UUID.fromString("abbaff01-e56a-484c-b832-8b17cf6cbfe8")
        val TRACKER_RX: UUID = UUID.fromString("abbaff02-e56a-484c-b832-8b17cf6cbfe8")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
