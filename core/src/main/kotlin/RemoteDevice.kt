package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.core.net.LocalEndpoint

sealed interface CommandResult {
    data object Success : CommandResult
    data class Failure(val reason: String) : CommandResult
}

/** A device that can receive commands. Implementations talk only to [LocalEndpoint]s or a paired Bluetooth device. */
fun interface RemoteDevice {
    suspend fun send(payload: String): CommandResult
}

/** Everything needed to reach a device. The credential never leaves the process except to that device. */
data class DeviceConnection(
    val protocolId: String,
    val endpoint: LocalEndpoint?,
    val credential: String? = null,
    /** Set instead of [endpoint] for devices controlled over Bluetooth. */
    val bluetoothAddress: String? = null,
) {
    override fun toString() = "DeviceConnection($protocolId, $endpoint)"
}

/** Creates the [RemoteDevice] for a connection. Implemented by the protocols module. */
fun interface RemoteDeviceFactory {
    /** [onNewCredential] is called when the device replaces its access token; the new value must be stored. */
    fun create(connection: DeviceConnection, onNewCredential: suspend (String) -> Unit): RemoteDevice
}
