package dev.airpulse.fitbit_air

/**
 * Android's Bluetooth service can die or restart (a crash of the stack, or
 * Bluetooth switched off mid-call). Every BluetoothGatt call then throws a
 * RuntimeException wrapping DeadObjectException; uncaught on the main thread
 * it crashes the app. Seen in the field from writeCharacteristic, both in a
 * session and in the Google Health handoff.
 */
internal object AirBluetoothService {
    private val binderDeath = setOf("android.os.DeadObjectException", "android.os.RemoteException")

    /** Whether [error] (or a cause) is the Bluetooth service's binder going away. */
    fun died(error: Throwable, names: Set<String> = binderDeath): Boolean =
        generateSequence(error) { it.cause }.take(8).any { cause ->
            generateSequence<Class<*>>(cause.javaClass) { it.superclass }.any { it.name in names }
        }

    /** Runs [action]; a dead Bluetooth service calls [onDeath] instead of crashing. Anything else is rethrown. */
    inline fun guard(onDeath: (Throwable) -> Unit, action: () -> Unit) {
        try {
            action()
        } catch (error: RuntimeException) {
            if (died(error)) onDeath(error) else throw error
        }
    }
}
