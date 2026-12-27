package io.github.rakiir.universalremote.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import io.github.rakiir.universalremote.protocols.bluetooth.BluetoothException
import io.github.rakiir.universalremote.protocols.bluetooth.HidDescriptor
import io.github.rakiir.universalremote.protocols.bluetooth.HidReport
import java.io.Closeable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** One period of acting as a remote. It cannot be used again after [close]. */
internal interface HidSession : Closeable {
    suspend fun register()
    suspend fun connect(address: String)
    suspend fun press(address: String, press: HidReport, release: HidReport)
}

/** Uses Android's own HID device profile, which exists since Android 9. */
@RequiresApi(Build.VERSION_CODES.P)
@SuppressLint("MissingPermission") // BluetoothRemote checks the permissions before every call.
internal class AndroidHidSession(
    private val context: Context,
    private val adapter: BluetoothAdapter,
    private val connectedAddress: MutableStateFlow<String?>,
) : HidSession {
    private val mutex = Mutex()
    private val profile = MutableStateFlow<BluetoothHidDevice?>(null)
    private val registered = MutableStateFlow(false)
    private var requestedProfile = false
    @Volatile private var closed = false

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(id: Int, proxy: BluetoothProfile) {
            if (closed) adapter.closeProfileProxy(id, proxy) else profile.value = proxy as BluetoothHidDevice
        }

        /** Bluetooth was turned off. Android reports the profile again when it is back on. */
        override fun onServiceDisconnected(id: Int) {
            profile.value = null
            registered.value = false
            if (!closed) connectedAddress.value = null
        }
    }

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, isRegistered: Boolean) {
            registered.value = isRegistered
            if (!isRegistered && !closed) connectedAddress.value = null
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            if (closed) return
            if (state == BluetoothProfile.STATE_CONNECTED) {
                connectedAddress.value = device.address
            } else {
                connectedAddress.compareAndSet(device.address, null)
            }
        }

        /** Some hosts ask for the current state while connecting: no key is pressed. */
        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            val size = when (id.toInt()) {
                HidDescriptor.KEYBOARD_REPORT -> HidDescriptor.KEYBOARD_BYTES
                HidDescriptor.CONSUMER_REPORT -> HidDescriptor.CONSUMER_BYTES
                else -> null
            }
            if (type == BluetoothHidDevice.REPORT_TYPE_INPUT && size != null) {
                profile.value?.replyReport(device, type, id, ByteArray(size))
            } else {
                profile.value?.reportError(device, BluetoothHidDevice.ERROR_RSP_INVALID_RPT_ID)
            }
        }

        /** Keyboard lights, which this remote does not have. */
        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            profile.value?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
        }
    }

    override suspend fun register() { mutex.withLock { registeredProfile() } }

    override suspend fun connect(address: String) { mutex.withLock { connect(registeredProfile(), address) } }

    override suspend fun press(address: String, press: HidReport, release: HidReport) = mutex.withLock {
        val hid = registeredProfile()
        val device = connect(hid, address)
        try {
            if (!hid.sendReport(device, press.id, press.data)) throw BluetoothException("The TV did not accept the button press")
            delay(PRESS_MILLIS)
        } finally {
            // Also when cancelled: otherwise the TV would think the button is held down.
            hid.sendReport(device, release.id, release.data)
        }
        Unit
    }

    private suspend fun registeredProfile(): BluetoothHidDevice {
        if (closed) throw BluetoothException("Bluetooth remote was stopped")
        if (!requestedProfile) {
            requestedProfile = adapter.getProfileProxy(context, profileListener, BluetoothProfile.HID_DEVICE)
        }
        val hid = withTimeoutOrNull(SETUP_TIMEOUT_MILLIS) { profile.filterNotNull().first() }
            ?: throw BluetoothException("This phone's maker has turned off the Bluetooth remote feature")
        // Android ends the registration whenever the app leaves the screen.
        if (!registered.value) {
            hid.registerApp(SETTINGS, null, null, context.mainExecutor, callback)
            withTimeoutOrNull(SETUP_TIMEOUT_MILLIS) { registered.first { it } }
                ?: throw BluetoothException("Could not start the Bluetooth remote. Close other apps that use this phone as a keyboard or remote.")
        }
        return hid
    }

    private suspend fun connect(hid: BluetoothHidDevice, address: String): BluetoothDevice {
        val device = adapter.getRemoteDevice(address)
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            throw BluetoothException("This phone is no longer paired with the TV. Open this device and choose Pair.")
        }
        if (connectedAddress.value == address) return device
        // Android can be the remote of one device at a time.
        connectedAddress.value?.let { other ->
            hid.disconnect(adapter.getRemoteDevice(other))
            withTimeoutOrNull(SETUP_TIMEOUT_MILLIS) { connectedAddress.first { it != other } }
        }
        if (connectedAddress.value != address) {
            hid.connect(device)
            withTimeoutOrNull(CONNECT_TIMEOUT_MILLIS) { connectedAddress.first { it == address } }
                ?: throw BluetoothException(
                    "Could not connect over Bluetooth. Check that the TV is on and nearby. If it still fails, " +
                        "remove this phone in the TV's Bluetooth settings and pair again.",
                )
            // The TV needs a moment before it listens to a new remote.
            delay(SETTLE_MILLIS)
        }
        return device
    }

    override fun close() {
        closed = true
        val hid = profile.value ?: return
        runCatching { hid.unregisterApp() } // Fails only if the permission was revoked, which ends it as well.
        adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid)
    }

    private companion object {
        const val SETUP_TIMEOUT_MILLIS = 4_000L
        const val CONNECT_TIMEOUT_MILLIS = 8_000L
        const val SETTLE_MILLIS = 400L
        const val PRESS_MILLIS = 40L

        val SETTINGS = BluetoothHidDeviceAppSdpSettings(
            "Universal Remote", "Remote control", "Universal Remote",
            BluetoothHidDevice.SUBCLASS1_KEYBOARD, HidDescriptor.BYTES,
        )
    }
}
