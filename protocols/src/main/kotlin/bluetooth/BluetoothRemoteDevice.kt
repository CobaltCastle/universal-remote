package io.github.rakiir.universalremote.protocols.bluetooth

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.RemoteDevice

/** Presses keys on a TV or streaming box that accepts Bluetooth remotes and keyboards. No network is involved. */
class BluetoothRemoteDevice(private val address: String?, private val link: BluetoothLink) : RemoteDevice {
    override suspend fun send(payload: String): CommandResult = try {
        val key = HidKey.parse(payload)
        if (address == null) {
            CommandResult.Failure("Not paired yet. Open this device and choose Pair.")
        } else {
            link.press(address, key.press(), key.release())
            CommandResult.Success
        }
    } catch (e: BluetoothException) {
        CommandResult.Failure(e.message.orEmpty())
    } catch (e: IllegalArgumentException) {
        CommandResult.Failure(e.message ?: "Invalid command")
    }
}
