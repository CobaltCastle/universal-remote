package io.github.rakiir.universalremote.core.bluetooth

/** A Bluetooth device address such as `AA:BB:CC:DD:EE:FF`. It can never be mistaken for a network host. */
object BluetoothAddress {
    private val PATTERN = Regex("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}")

    fun isValid(address: String): Boolean = PATTERN.matches(address)
}
