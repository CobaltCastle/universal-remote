package io.github.rakiir.universalremote.protocols.bluetooth

import java.io.IOException

/** Something that stops Bluetooth from working. The message is shown to the user. */
class BluetoothException(message: String) : IOException(message)

/** The phone's Bluetooth radio, acting as a remote. The app implements it with Android's HID device profile. */
fun interface BluetoothLink {
    /**
     * Connects to the paired device at [address] if needed, then sends [press]
     * followed by [release]. Throws [BluetoothException] if that is not possible.
     */
    suspend fun press(address: String, press: HidReport, release: HidReport)

    companion object {
        val UNAVAILABLE = BluetoothLink { _, _, _ -> throw BluetoothException("Bluetooth is not available") }
    }
}
