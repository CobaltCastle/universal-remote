package io.github.rakiir.universalremote.protocols.bluetooth

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.ConnectionResult
import io.github.rakiir.universalremote.core.RemoteDevice

/** Presses keys on a TV or streaming box that accepts Bluetooth remotes and keyboards. No network is involved. */
class BluetoothRemoteDevice(private val address: String?, private val link: BluetoothLink) : RemoteDevice {
    /** The connection is made with the first key, so there is nothing to check before. */
    override suspend fun connect(): ConnectionResult =
        if (address == null) ConnectionResult.NeedsPairing(NOT_PAIRED) else ConnectionResult.Unverified

    override suspend fun send(payload: String): CommandResult = try {
        val key = HidKey.parse(payload)
        if (address == null) {
            CommandResult.Failure(NOT_PAIRED)
        } else {
            link.press(address, key.press(), key.release())
            CommandResult.Success
        }
    } catch (e: BluetoothException) {
        CommandResult.Failure(e.message.orEmpty())
    } catch (e: IllegalArgumentException) {
        CommandResult.Failure(e.message ?: "Invalid command")
    }

    private companion object {
        const val NOT_PAIRED = "Not paired yet. Open this device and choose Pair."
    }
}
