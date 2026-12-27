package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.models.CommandStep
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.catalog.ProtocolDefinition
import io.github.rakiir.universalremote.models.catalog.Transport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagersTest {
    private val secrets = mutableMapOf<String, String>()
    private val credentials = object : DeviceCredentials {
        override suspend fun get(deviceId: String) = secrets[deviceId]
        override suspend fun put(deviceId: String, secret: String) { secrets[deviceId] = secret }
        override suspend fun has(deviceId: String) = deviceId in secrets
        override suspend fun remove(deviceId: String) { secrets -= deviceId }
    }
    private val store = object : DeviceStore {
        private val all = MutableStateFlow<Map<String, Device>>(emptyMap())
        override fun observeAll(): Flow<List<Device>> = all.map { it.values.toList() }
        override fun observe(id: String): Flow<Device?> = all.map { it[id] }
        override suspend fun get(id: String) = all.value[id]
        override suspend fun save(device: Device) { all.value += device.id to device }
        override suspend fun delete(id: String) { all.value -= id }
    }
    private val protocols = listOf("brand-a", "brand-b").map {
        ProtocolDefinition(it, it, Transport.WEBSOCKET, 3001, requiresCredentials = true, description = "")
    } + ProtocolDefinition("bt", "bt", Transport.BLUETOOTH, description = "")
    private val manager = DeviceManager(store, credentials) { id -> protocols.firstOrNull { it.id == id } }
    private val tv = Device("1", "TV", "tv", "brand-a", host = "192.168.1.20", port = 3000)

    @Test fun pairingStoresAccessAndTheWorkingPort() = runBlocking {
        assertNull(manager.save(tv))
        assertTrue(manager.needsPairing(tv))
        manager.paired("1", 3001, useTls = true, credential = "secret")
        assertFalse(manager.needsPairing(tv))
        assertEquals(tv.copy(port = 3001, useTls = true), store.get("1"))
    }

    /** One brand's secret must never be sent to another brand's TV. */
    @Test fun changingTheProtocolForgetsTheCredential() = runBlocking {
        manager.save(tv, "secret")
        manager.save(tv.copy(name = "Renamed"))
        assertEquals("secret", secrets["1"])
        manager.save(tv.copy(protocolId = "brand-b"))
        assertTrue(secrets.isEmpty())
    }

    @Test fun invalidDevicesAreNotSaved() = runBlocking {
        val invalid = listOf(
            tv.copy(name = " "), tv.copy(host = "8.8.8.8"), tv.copy(host = "tv.example.com"), tv.copy(host = null),
            tv.copy(port = 0), tv.copy(protocolId = "unknown"),
        )
        invalid.forEach { assertNotNull("$it", manager.save(it)) }
        assertNull(store.get("1"))
    }

    @Test fun bluetoothDevicesNeedNoNetworkAddress() = runBlocking {
        val connections = mutableListOf<DeviceConnection>()
        val commands = CommandManager(store, credentials, { connection, _ ->
            connections += connection
            RemoteDevice { CommandResult.Success }
        })
        val bluetooth = tv.copy(protocolId = "bt", host = null, port = null)
        assertNull(manager.save(bluetooth))
        assertTrue(manager.needsPairing(bluetooth))
        manager.bluetoothPaired("1", "AA:BB:CC:DD:EE:FF")
        assertFalse(manager.needsPairing(store.get("1")!!))
        commands.send("1", "HOME")
        assertEquals(DeviceConnection("bt", null, null, "AA:BB:CC:DD:EE:FF"), connections.single())

        assertNotNull(manager.save(bluetooth.copy(host = "192.168.1.20")))
        assertNotNull("a network TV needs a network address", manager.save(tv.copy(host = "AA:BB:CC:DD:EE:FF")))
    }

    @Test fun commandsReachTheDeviceAndRenewedCredentialsAreKept() = runBlocking {
        val sent = mutableListOf<String>()
        val commands = CommandManager(store, credentials, { connection, onNewCredential ->
            RemoteDevice { payload ->
                sent += "${connection.credential}:$payload"
                onNewCredential("new")
                CommandResult.Success
            }
        })
        manager.save(tv, "old")
        val results = commands.run(listOf(CommandStep("1", "on"), CommandStep(null, "gone"), CommandStep("1", "mute")))
        assertEquals(listOf("old:on", "new:mute"), sent)
        assertEquals(CommandResult.Failure("This device no longer exists"), results[1])
        val blocked = commands.send(tv.copy(host = "8.8.8.8"), "on") as CommandResult.Failure
        assertTrue(blocked.reason.startsWith("Blocked"))
    }
}
