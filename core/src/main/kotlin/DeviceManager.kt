package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.core.bluetooth.BluetoothAddress
import io.github.rakiir.universalremote.core.discovery.DeviceMatcher
import io.github.rakiir.universalremote.core.discovery.FoundDevice
import io.github.rakiir.universalremote.core.discovery.KnownDevice
import io.github.rakiir.universalremote.core.discovery.Sameness
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalNetworkPolicy
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.DeviceIdentifier
import io.github.rakiir.universalremote.models.SavedConnection
import io.github.rakiir.universalremote.models.catalog.ProtocolDefinition
import io.github.rakiir.universalremote.models.catalog.Transport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where devices are kept, with their connections and identifiers. The app implements it with its on-device database. */
interface DeviceStore {
    fun observeAll(): Flow<List<Device>>
    fun observe(id: String): Flow<Device?>
    suspend fun get(id: String): Device?
    suspend fun save(device: Device)
    suspend fun delete(id: String)
}

/** Where secrets are kept, one per connection. The app implements it with the Android Keystore. */
interface DeviceCredentials {
    suspend fun get(connectionId: String): String?
    suspend fun put(connectionId: String, secret: String)
    suspend fun has(connectionId: String): Boolean
    suspend fun remove(connectionId: String)
}

/** What became of a device that was found on the network again. */
enum class Rediscovery {
    /** It is where it was. */
    UNCHANGED,
    /** Its address changed and has been updated. */
    MOVED,
    /** Its address changed, but it uses a credential that would travel unprotected, so the user has to confirm first. */
    NEEDS_CONFIRMATION,
}

/**
 * Adds, changes and removes devices, and keeps their credentials consistent with them.
 *
 * A credential belongs to one physical device. It is dropped as soon as its
 * connection could point to another one: after a change of protocol, or of address
 * unless the device there proves to be the same.
 */
class DeviceManager(
    private val store: DeviceStore,
    private val credentials: DeviceCredentials,
    private val identity: IdentityProbe = IdentityProbe { _, _, _ -> null },
    private val now: () -> Long = System::currentTimeMillis,
    private val protocol: suspend (String) -> ProtocolDefinition?,
) {
    private val mutex = Mutex()
    val devices: Flow<List<Device>> = store.observeAll()
    fun device(id: String): Flow<Device?> = store.observe(id)

    /**
     * Saves a device and returns null, or returns what is wrong with it.
     * [secrets] holds new credentials by connection id; an empty one removes it.
     */
    suspend fun save(device: Device, secrets: Map<String, String> = emptyMap()): String? = mutex.withLock { saveLocked(device, secrets) }

    private suspend fun saveLocked(device: Device, secrets: Map<String, String> = emptyMap()): String? {
        validate(device)?.let { return it }
        val previous = store.get(device.id)
        for (old in previous?.connections.orEmpty()) {
            val new = device.connection(old.id)
            if (new == null || !mayKeepCredential(previous!!, old, new)) credentials.remove(old.id)
        }
        store.save(device)
        for ((connectionId, secret) in secrets) {
            if (device.connection(connectionId) == null) continue
            if (secret.isEmpty()) credentials.remove(connectionId) else credentials.put(connectionId, secret)
        }
        return null
    }

    private suspend fun mayKeepCredential(device: Device, old: SavedConnection, new: SavedConnection): Boolean {
        // A secret for one kind of device must never be sent to another kind.
        if (old.protocolId != new.protocolId) return false
        if (old.host == new.host) return true
        if (!credentials.has(old.id)) return true
        val host = new.host ?: return false
        if (BluetoothAddress.isValid(host)) return false
        val found = runCatching {
            identity.identify(new.protocolId, LocalEndpoint(LocalNetworkPolicy.requireLocal(host), new.port!!, new.useTls), new.descriptionLocation)
        }.getOrNull() ?: return false
        return DeviceMatcher.compare(device.identifiers, found.identifiers) == Sameness.SAME
    }

    suspend fun validate(device: Device): String? {
        if (device.name.isBlank()) return "Give the device a name"
        if (device.connections.map { it.id }.toSet().size != device.connections.size) return "Two connections have the same id"
        return device.connections.firstNotNullOfOrNull { validate(it) }
    }

    suspend fun validate(connection: SavedConnection): String? {
        val definition = protocol(connection.protocolId) ?: return "Unknown protocol"
        when (definition.transport) {
            Transport.MOCK, Transport.INFRARED -> return null
            Transport.BLUETOOTH ->
                // The address is unknown until the user has paired the phone with the TV.
                return if (connection.host?.let(BluetoothAddress::isValid) == false) "That is not a Bluetooth address" else null
            else -> Unit
        }
        val host = connection.host?.trim().orEmpty()
        if (host.isEmpty()) return "Enter the device's IP address or local host name"
        if (!LocalNetworkPolicy.isIpLiteral(host) && !LocalNetworkPolicy.isLocalHostname(host)) {
            return "Only local addresses are allowed (for example 192.168.1.20 or tv.local)"
        }
        if (LocalNetworkPolicy.isIpLiteral(host) && runCatching { LocalNetworkPolicy.requireLocal(host) }.isFailure) {
            return "$host is not a local-network address"
        }
        if (connection.port !in 1..65535) return "Enter a port between 1 and 65535"
        return null
    }

    suspend fun toggleFavorite(device: Device) = update(device.id) { it.copy(favorite = !it.favorite) }

    /** Removes the device with its connections, own commands and credentials. Remotes and activities are kept. */
    suspend fun delete(id: String) = mutex.withLock {
        store.get(id)?.connections.orEmpty().forEach { credentials.remove(it.id) }
        store.delete(id)
    }

    /** Adds or changes one connection. Returns what is wrong with it, or null. */
    suspend fun saveConnection(deviceId: String, connection: SavedConnection, secret: String? = null, preferred: Boolean = false): String? =
        mutex.withLock {
            val device = store.get(deviceId) ?: return "This device no longer exists"
            saveLocked(device.with(connection, preferred), secret?.let { mapOf(connection.id to it) }.orEmpty())
        }

    /** Removes one way to control a device. The device itself stays, even without any connection. */
    suspend fun removeConnection(deviceId: String, connectionId: String) = mutex.withLock {
        val device = store.get(deviceId) ?: return
        saveLocked(
            device.copy(
                connections = device.connections.filter { it.id != connectionId },
                preferredConnectionId = device.preferredConnectionId.takeIf { it != connectionId },
            ),
        )
        Unit
    }

    suspend fun prefer(deviceId: String, connectionId: String) = update(deviceId) { device ->
        if (device.connection(connectionId) == null) device else device.copy(preferredConnectionId = connectionId)
    }

    /** Remembers that the user saw the device react. */
    suspend fun confirmed(deviceId: String, connectionId: String) = update(deviceId) { device ->
        device.connection(connectionId)?.let { device.with(it.copy(confirmedAtEpochMillis = now())) } ?: device
    }

    suspend fun needsPairing(device: Device): Boolean = device.preferred?.let { needsPairing(it) } ?: false

    suspend fun needsPairing(connection: SavedConnection): Boolean {
        val definition = protocol(connection.protocolId) ?: return false
        if (definition.transport == Transport.BLUETOOTH) return connection.host == null
        return definition.requiresCredentials && !credentials.has(connection.id)
    }

    /** Remembers which paired Bluetooth device this is. Android itself keeps the pairing keys. */
    suspend fun bluetoothPaired(deviceId: String, connectionId: String, address: String) {
        require(BluetoothAddress.isValid(address))
        update(deviceId) { device ->
            device.connection(connectionId)?.let { device.with(it.copy(host = address, port = null, useTls = false)) } ?: device
        }
    }

    /**
     * Stores the result of pairing: the port that worked, the access the TV
     * granted, and what it said about itself. Pairing was approved on the TV
     * itself, so what is learned here belongs to this device.
     */
    suspend fun paired(
        deviceId: String,
        connectionId: String,
        port: Int,
        useTls: Boolean,
        credential: String,
        identifiers: Set<DeviceIdentifier> = emptySet(),
    ) = mutex.withLock {
        val device = store.get(deviceId) ?: return
        val connection = device.connection(connectionId) ?: return
        store.save(
            learn(device, identifiers).with(connection.copy(port = port, useTls = useTls, lastSeenAtEpochMillis = now())),
        )
        credentials.put(connectionId, credential)
    }

    /**
     * Remembers what a device answered when it was first used, so that it is
     * recognised later. A device that has a proven identity keeps it.
     */
    suspend fun identified(deviceId: String, identifiers: Set<DeviceIdentifier>) = mutex.withLock {
        val device = store.get(deviceId) ?: return
        if (device.identifiers.any { it.kind.isStable } && DeviceMatcher.compare(device.identifiers, identifiers) != Sameness.SAME) return
        store.save(learn(device, identifiers))
    }

    /**
     * Handles a device that a search found again. Only a [KnownDevice.Confirmed]
     * match changes anything without asking.
     */
    suspend fun rediscovered(deviceId: String, found: FoundDevice): Rediscovery = mutex.withLock {
        val device = store.get(deviceId) ?: return Rediscovery.UNCHANGED
        if (DeviceMatcher.compare(device.identifiers, found.identifiers) != Sameness.SAME) return Rediscovery.NEEDS_CONFIRMATION
        val moving = moving(device, found)
        val exposed = moving.any { !it.useTls && credentials.has(it.id) }
        if (exposed) return Rediscovery.NEEDS_CONFIRMATION
        store.save(relocate(learn(device, found.identifiers), found, moving))
        if (moving.isEmpty()) Rediscovery.UNCHANGED else Rediscovery.MOVED
    }

    /**
     * The user says that [found] is this device. Credentials survive only if an
     * identifier proves it as well; otherwise the TV has to be paired again.
     * Returns what is wrong, or null.
     */
    suspend fun confirmSame(deviceId: String, found: FoundDevice): String? = mutex.withLock {
        val device = store.get(deviceId) ?: return "This device no longer exists"
        val sameness = DeviceMatcher.compare(device.identifiers, found.identifiers)
        if (sameness == Sameness.DIFFERENT) return "This is another device than ${device.name}: it has a different serial number"
        val moving = moving(device, found)
        if (sameness != Sameness.SAME) moving.forEach { credentials.remove(it.id) }
        store.save(relocate(learn(device, found.identifiers), found, moving))
        null
    }

    /** Connections whose service the device offers at an address other than the saved one. Host names follow the device by themselves. */
    private fun moving(device: Device, found: FoundDevice): List<SavedConnection> = device.connections.filter { connection ->
        val host = connection.host
        found.service(connection.protocolId) != null && host != null && LocalNetworkPolicy.isIpLiteral(host) && host != found.key
    }

    private fun relocate(device: Device, found: FoundDevice, moving: List<SavedConnection>): Device =
        device.copy(connections = device.connections.map { connection ->
            val service = found.service(connection.protocolId)
            when {
                service == null -> connection
                connection.host != found.key && moving.none { it.id == connection.id } -> connection
                else -> connection.copy(
                    host = found.key,
                    descriptionLocation = service.descriptionLocation ?: connection.descriptionLocation,
                    discoveredName = service.name,
                    discoveredModel = service.model ?: connection.discoveredModel,
                    lastSeenAtEpochMillis = now(),
                )
            }
        })

    /** Adds identifiers, except those another device already has: one of the two would be wrong. */
    private suspend fun learn(device: Device, identifiers: Set<DeviceIdentifier>): Device {
        val taken = store.observeAll().first().filter { it.id != device.id }.flatMap { it.identifiers }.toSet()
        return device.copy(identifiers = device.identifiers + identifiers.filter { !it.kind.isStable || it !in taken })
    }

    private suspend fun update(deviceId: String, change: (Device) -> Device) = mutex.withLock {
        store.get(deviceId)?.let { store.save(change(it)) }
        Unit
    }
}
