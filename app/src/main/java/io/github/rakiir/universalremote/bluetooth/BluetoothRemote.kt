package io.github.rakiir.universalremote.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import io.github.rakiir.universalremote.protocols.bluetooth.BluetoothException
import io.github.rakiir.universalremote.protocols.bluetooth.BluetoothLink
import io.github.rakiir.universalremote.protocols.bluetooth.HidReport
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine

enum class BluetoothReadiness { UNSUPPORTED, NEEDS_PERMISSION, OFF, READY }

/** A TV or box that is paired with this phone in Android's Bluetooth settings. */
data class BluetoothHost(val address: String, val name: String, val connected: Boolean)

/**
 * Lets this phone act as a Bluetooth remote. It never scans for devices: the TV
 * looks for the phone. It is a remote only while the app is on the screen, and
 * [release] ends that.
 */
@SuppressLint("MissingPermission") // Every use is behind readiness(), and a permission revoked in between is caught.
class BluetoothRemote(private val context: Context) : BluetoothLink {
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val connectedAddress = MutableStateFlow<String?>(null)
    private var session: HidSession? = null

    fun readiness(): BluetoothReadiness = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.P || adapter == null -> BluetoothReadiness.UNSUPPORTED
        REQUIRED_PERMISSIONS.any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } ->
            BluetoothReadiness.NEEDS_PERMISSION
        !adapter.isEnabled -> BluetoothReadiness.OFF
        else -> BluetoothReadiness.READY
    }

    /** The name the TV shows for this phone. */
    fun phoneName(): String? = if (readiness() == BluetoothReadiness.READY) adapter?.name else null

    /** Starts offering the remote, so that a TV that pairs now recognises one. */
    suspend fun prepare() = guarded { it.register() }

    suspend fun connect(address: String) = guarded { it.connect(address) }

    override suspend fun press(address: String, press: HidReport, release: HidReport) =
        guarded { it.press(address, press, release) }

    /** Stops being a remote and closes any connection. The next command starts again. */
    fun release() {
        val ended = synchronized(this) { session.also { session = null } }
        ended?.close()
        connectedAddress.value = null
    }

    /** Devices already paired with this phone that could be a TV, kept up to date while collected. */
    fun hosts(): Flow<List<BluetoothHost>> = combine(pairedDevices(), connectedAddress) { devices, connected ->
        devices.map { BluetoothHost(it.address, it.name ?: "Unnamed device", it.address == connected) }
            .sortedWith(compareBy({ !it.connected }, { it.name.lowercase() }))
    }

    private fun pairedDevices(): Flow<List<BluetoothDevice>> = callbackFlow {
        fun update() {
            val ready = readiness() == BluetoothReadiness.READY
            trySend(if (ready) adapter?.bondedDevices.orEmpty().filter(::couldBeTv) else emptyList())
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = update()
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Android's Bluetooth runs as its own app, so this must be exported. Only the system may send this broadcast.
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        update()
        awaitClose { context.unregisterReceiver(receiver) }
    }

    /** Hides only what is certainly not a TV; many boxes describe themselves loosely. */
    private fun couldBeTv(device: BluetoothDevice): Boolean {
        val kind = device.bluetoothClass ?: return true
        return kind.majorDeviceClass !in NOT_TV_MAJOR && kind.deviceClass !in NOT_TV
    }

    private suspend fun guarded(block: suspend (HidSession) -> Unit) {
        when (readiness()) {
            BluetoothReadiness.UNSUPPORTED -> throw BluetoothException("This phone cannot act as a Bluetooth remote")
            BluetoothReadiness.NEEDS_PERMISSION -> throw BluetoothException(PERMISSION_NEEDED)
            BluetoothReadiness.OFF -> throw BluetoothException("Turn on Bluetooth first")
            BluetoothReadiness.READY -> Unit
        }
        try {
            block(currentSession())
        } catch (e: SecurityException) {
            throw BluetoothException(PERMISSION_NEEDED)
        }
    }

    private fun currentSession(): HidSession = synchronized(this) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || adapter == null) {
            throw BluetoothException("This phone cannot act as a Bluetooth remote")
        }
        session ?: AndroidHidSession(context, adapter, connectedAddress).also { session = it }
    }

    companion object {
        private const val PERMISSION_NEEDED = "Bluetooth is not allowed yet. Open this device and choose Pair."

        /** Runtime permissions; before Android 12 the ones in the manifest are enough. */
        val REQUIRED_PERMISSIONS: List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            emptyList()
        }

        private val NOT_TV_MAJOR = setOf(
            BluetoothClass.Device.Major.PERIPHERAL, BluetoothClass.Device.Major.WEARABLE, BluetoothClass.Device.Major.HEALTH,
        )
        private val NOT_TV = setOf(
            BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES, BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
            BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE, BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO,
        )
    }
}
