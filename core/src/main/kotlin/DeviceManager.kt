package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.core.bluetooth.BluetoothAddress
import io.github.rakiir.universalremote.core.net.LocalNetworkPolicy
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.catalog.ProtocolDefinition
import io.github.rakiir.universalremote.models.catalog.Transport
import kotlinx.coroutines.flow.Flow

/** Where devices are kept. The app implements it with its on-device database. */
interface DeviceStore {
    fun observeAll(): Flow<List<Device>>
    fun observe(id: String): Flow<Device?>
    suspend fun get(id: String): Device?
    suspend fun save(device: Device)
    suspend fun delete(id: String)
}

/** Where device secrets are kept. The app implements it with the Android Keystore. */
interface DeviceCredentials {
    suspend fun get(deviceId: String): String?
    suspend fun put(deviceId: String, secret: String)
    suspend fun has(deviceId: String): Boolean
    suspend fun remove(deviceId: String)
}

/** Adds, changes and removes devices, and keeps their credentials consistent with them. */
class DeviceManager(
    private val store: DeviceStore,
    private val credentials: DeviceCredentials,
    private val protocol: suspend (String) -> ProtocolDefinition?,
) {
    val devices: Flow<List<Device>> = store.observeAll()
    fun device(id: String): Flow<Device?> = store.observe(id)

    /**
     * Saves a device and returns null, or returns what is wrong with it. A null
     * [credential] keeps the stored one and an empty one removes it.
     */
    suspend fun save(device: Device, credential: String? = null): String? {
        validate(device)?.let { return it }
        val previous = store.get(device.id)
        store.save(device)
        when {
            // A secret for one kind of device must never be sent to another kind.
            credential == null -> if (previous != null && previous.protocolId != device.protocolId) credentials.remove(device.id)
            credential.isEmpty() -> credentials.remove(device.id)
            else -> credentials.put(device.id, credential)
        }
        return null
    }

    suspend fun validate(device: Device): String? {
        if (device.name.isBlank()) return "Give the device a name"
        val definition = protocol(device.protocolId) ?: return "Unknown protocol"
        if (definition.transport == Transport.MOCK) return null
        if (definition.transport == Transport.BLUETOOTH) {
            // The address is unknown until the user has paired the phone with the TV.
            return if (device.host?.let(BluetoothAddress::isValid) == false) "That is not a Bluetooth address" else null
        }
        val host = device.host?.trim().orEmpty()
        if (host.isEmpty()) return "Enter the device's IP address or local host name"
        if (!LocalNetworkPolicy.isIpLiteral(host) && !LocalNetworkPolicy.isLocalHostname(host)) {
            return "Only local addresses are allowed (for example 192.168.1.20 or tv.local)"
        }
        if (LocalNetworkPolicy.isIpLiteral(host) && runCatching { LocalNetworkPolicy.requireLocal(host) }.isFailure) {
            return "$host is not a local-network address"
        }
        if (device.port !in 1..65535) return "Enter a port between 1 and 65535"
        return null
    }

    suspend fun toggleFavorite(device: Device) = store.save(device.copy(favorite = !device.favorite))

    /** Removes the device with its own commands and credential. Remotes and activities are kept. */
    suspend fun delete(id: String) = store.delete(id)

    suspend fun needsPairing(device: Device): Boolean {
        val definition = protocol(device.protocolId) ?: return false
        if (definition.transport == Transport.BLUETOOTH) return device.host == null
        return definition.requiresCredentials && !credentials.has(device.id)
    }

    /** Remembers which paired Bluetooth device this is. Android itself keeps the pairing keys. */
    suspend fun bluetoothPaired(deviceId: String, address: String) {
        require(BluetoothAddress.isValid(address))
        val device = store.get(deviceId) ?: return
        store.save(device.copy(host = address, port = null, useTls = false))
    }

    /** Stores the result of pairing: the port that worked and the access the TV granted. */
    suspend fun paired(deviceId: String, port: Int, useTls: Boolean, credential: String) {
        val device = store.get(deviceId) ?: return
        store.save(device.copy(port = port, useTls = useTls))
        credentials.put(deviceId, credential)
    }
}
