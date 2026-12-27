package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.models.DeviceCapabilities
import io.github.rakiir.universalremote.models.RemoteCommand

sealed interface CommandResult {
    data object Success : CommandResult
    data class Failure(val reason: String) : CommandResult
}

/** What trying to reach a device showed. Only [Connected] means that the device itself accepted this phone. */
sealed interface ConnectionResult {
    data object Connected : ConnectionResult
    /** The protocol has no way to tell, for example infrared. Only the user can see whether it works. */
    data object Unverified : ConnectionResult
    data class NeedsPairing(val reason: String) : ConnectionResult
    data class Failed(val reason: String) : ConnectionResult
}

/** What every protocol offers. One implementation per protocol; nothing outside of it knows how that protocol works. */
interface RemoteDriver {
    /** Checks that the device can be reached and accepts this phone. Changes nothing on the device. */
    suspend fun connect(): ConnectionResult
    suspend fun disconnect()
    suspend fun sendCommand(command: RemoteCommand): CommandResult
    suspend fun getCapabilities(): DeviceCapabilities
}

/** A device that can receive commands. Implementations talk only to [LocalEndpoint]s, a paired Bluetooth device or the infrared transmitter. */
fun interface RemoteDevice : RemoteDriver {
    suspend fun send(payload: String): CommandResult

    override suspend fun sendCommand(command: RemoteCommand): CommandResult = send(command.payload)
    override suspend fun connect(): ConnectionResult = ConnectionResult.Unverified
    override suspend fun disconnect() = Unit
    override suspend fun getCapabilities(): DeviceCapabilities = DeviceCapabilities.UNKNOWN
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
