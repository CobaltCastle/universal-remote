package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.models.CommandStep
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.DeviceCapabilities
import io.github.rakiir.universalremote.models.DeviceIdentifier
import io.github.rakiir.universalremote.models.IdentifierKind
import io.github.rakiir.universalremote.models.SavedConnection
import io.github.rakiir.universalremote.models.catalog.CommandDefinition
import io.github.rakiir.universalremote.models.catalog.ProtocolDefinition
import io.github.rakiir.universalremote.models.catalog.Transport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagersTest {
    private val credentials = FakeCredentials()
    private val secrets = credentials.secrets
    private val store = FakeStore()
    private val protocols = listOf("brand-a", "brand-b").map {
        ProtocolDefinition(it, it, Transport.WEBSOCKET, 3001, requiresCredentials = true, description = "")
    } + ProtocolDefinition("bt", "bt", Transport.BLUETOOTH, description = "") +
        ProtocolDefinition("ir", "ir", Transport.INFRARED, description = "")
    private val manager = DeviceManager(store, credentials, now = { 5 }) { id -> protocols.firstOrNull { it.id == id } }
    private val connection = SavedConnection("c1", "brand-a", "192.168.1.20", 3000)
    private val tv = Device("1", "TV", "tv").with(connection)
    private fun Device.having(change: SavedConnection.() -> SavedConnection) = with(preferred!!.change())

    @Test fun pairingStoresAccessAndTheWorkingPort() = runBlocking {
        assertNull(manager.save(tv))
        assertTrue(manager.needsPairing(tv))
        val serial = DeviceIdentifier.of(IdentifierKind.SERIAL_NUMBER, "S1")!!
        manager.paired("1", "c1", 3001, useTls = true, credential = "secret", identifiers = setOf(serial))
        assertFalse(manager.needsPairing(tv))
        assertEquals(
            tv.copy(identifiers = setOf(serial)).having { copy(port = 3001, useTls = true, lastSeenAtEpochMillis = 5) },
            store.get("1"),
        )
    }

    /** One brand's secret must never be sent to another brand's TV. */
    @Test fun changingTheProtocolForgetsTheCredential() = runBlocking {
        manager.save(tv, mapOf("c1" to "secret"))
        manager.save(tv.copy(name = "Renamed"))
        assertEquals("secret", secrets["c1"])
        manager.save(tv.having { copy(protocolId = "brand-b") })
        assertTrue(secrets.isEmpty())
    }

    @Test fun invalidDevicesAreNotSaved() = runBlocking {
        val invalid = listOf(
            tv.copy(name = " "), tv.having { copy(host = "8.8.8.8") }, tv.having { copy(host = "tv.example.com") },
            tv.having { copy(host = null) }, tv.having { copy(port = 0) }, tv.having { copy(protocolId = "unknown") },
            tv.copy(connections = listOf(connection, connection)),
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
        val bluetooth = tv.having { copy(protocolId = "bt", host = null, port = null) }
        assertNull(manager.save(bluetooth))
        assertTrue(manager.needsPairing(bluetooth))
        manager.bluetoothPaired("1", "c1", "AA:BB:CC:DD:EE:FF")
        assertFalse(manager.needsPairing(store.get("1")!!))
        commands.send("1", "HOME")
        assertEquals(DeviceConnection("bt", null, null, "AA:BB:CC:DD:EE:FF"), connections.single())

        assertNotNull(manager.save(bluetooth.having { copy(host = "192.168.1.20") }))
        assertNotNull("a network TV needs a network address", manager.save(tv.having { copy(host = "AA:BB:CC:DD:EE:FF") }))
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
        manager.save(tv, mapOf("c1" to "old"))
        val results = commands.run(listOf(CommandStep("1", "on"), CommandStep(null, "gone"), CommandStep("1", "mute")))
        assertEquals(listOf("old:on", "new:mute"), sent)
        assertEquals(CommandResult.Failure("This device no longer exists"), results[1])
        val blocked = commands.send(tv.having { copy(host = "8.8.8.8") }, "on") as CommandResult.Failure
        assertTrue(blocked.reason.startsWith("Blocked"))
    }

    @Test fun aDeviceKeepsExistingWithoutConnections() = runBlocking {
        manager.save(tv.with(SavedConnection("ir", "ir")), mapOf("c1" to "secret"))
        manager.removeConnection("1", "c1")
        assertEquals("ir", store.get("1")!!.preferred!!.id)
        assertTrue("the credential goes with its connection", secrets.isEmpty())
        manager.removeConnection("1", "ir")
        assertEquals("TV", store.get("1")!!.name)
        val commands = CommandManager(store, credentials, { _, _ -> error("nothing to create") })
        assertTrue(commands.send("1", "x") is CommandResult.Failure)
    }

    /** Buttons made for the network connection still work after the user prefers infrared, and the other way round. */
    @Test fun buttonsFollowThePreferredConnection() = runBlocking {
        val sent = mutableListOf<String>()
        val source = object : CommandSource {
            override suspend fun commands(device: Device, connection: SavedConnection) = when (connection.protocolId) {
                "ir" -> listOf(CommandDefinition("vol-up", "Volume up", "ir-up"), CommandDefinition("mute", "Mute", "ir-mute"))
                else -> listOf(
                    CommandDefinition("vol-up", "Volume up", "net-up"),
                    CommandDefinition("power", "Power", "net-power"),
                    CommandDefinition("app", "App", "net-app"),
                )
            }
            override suspend fun customCommandProtocol(deviceId: String, payload: String) = if (payload == "own") "brand-a" else null
        }
        val commands = CommandManager(store, credentials, { target, _ ->
            RemoteDevice { payload -> sent += "${target.protocolId}:$payload"; CommandResult.Success }
        }, source)
        manager.save(tv.with(SavedConnection("ir", "ir")))
        listOf("net-up", "ir-up", "ir-mute").forEach { commands.send("1", it) }
        manager.prefer("1", "ir")
        listOf("net-up", "net-app", "own").forEach { commands.send("1", it) }
        assertEquals(listOf("brand-a:net-up", "brand-a:net-up", "ir:ir-mute", "ir:ir-up", "brand-a:net-app", "brand-a:own"), sent)

        sent.clear()
        val device = store.get("1")!!
        device.connections.forEach { assertEquals(CommandResult.Success, commands.identify(device, it)) }
        assertEquals("identifying never uses power", listOf("brand-a:net-up", "ir:ir-up"), sent)
    }

    @Test fun onlyButtonsTheDeviceKnowsAreOffered() = runBlocking {
        val source = object : CommandSource by CommandSource.NONE {
            override suspend fun commands(device: Device, connection: SavedConnection) =
                listOf(CommandDefinition("a", "A", "1"), CommandDefinition("b", "B", "2"))
        }
        fun manager(supported: Set<String>?) = CommandManager(store, credentials, { _, _ ->
            object : RemoteDevice {
                override suspend fun send(payload: String) = CommandResult.Success
                override suspend fun connect() = ConnectionResult.Connected
                override suspend fun getCapabilities() = DeviceCapabilities(emptySet(), supported)
            }
        }, source)
        assertEquals(listOf("a", "b"), manager(null).supportedCommands(tv, connection).map { it.id })
        assertEquals(listOf("b"), manager(setOf("2")).supportedCommands(tv, connection).map { it.id })
        assertEquals(ConnectionResult.Connected, manager(null).connect(tv, connection))
        assertTrue(manager(null).connect(tv, connection.copy(host = "8.8.8.8")) is ConnectionResult.Failed)
    }
}
