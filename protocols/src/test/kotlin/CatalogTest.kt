package io.github.rakiir.universalremote.protocols

import io.github.rakiir.universalremote.models.catalog.CatalogParser
import io.github.rakiir.universalremote.models.catalog.CatalogValidationException
import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.DeviceConnection
import io.github.rakiir.universalremote.core.net.ClientIdentity
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.infrared.IrPayload
import io.github.rakiir.universalremote.protocols.infrared.IrProtocol
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket

class CatalogTest {
    private fun catalog() = CatalogParser.parse(
        listOf("../app/src/main/assets/catalog/catalog.json", "app/src/main/assets/catalog/catalog.json")
            .map(::File).first { it.exists() }.readText(),
    )

    /** The real catalog bundled in the APK must always parse and only use implemented protocols. */
    @Test fun bundledCatalogIsValid() {
        val catalog = catalog()
        assertTrue(catalog.manufacturers.isNotEmpty())
        catalog.protocols.forEach { assertTrue("${it.id} has no implementation", it.id in Protocols.IMPLEMENTED) }
        catalog.protocols.forEach { assertEquals(it.id, Protocols.pairingMethod(it.id) != null, it.requiresCredentials) }
        assertEquals("each network protocol has a driver definition",
            Protocols.IMPLEMENTED - setOf(Protocols.GENERIC_HTTP, Protocols.DEMO, Protocols.BLUETOOTH_HID, Protocols.INFRARED),
            catalog.networkDrivers.map { it.protocolId }.toSet())
        catalog.networkDrivers.forEach { driver ->
            assertEquals(driver.protocolId, Protocols.pairingMethod(driver.protocolId)?.name ?: "NONE", driver.authentication.name)
            assertEquals(driver.protocolId, catalog.protocol(driver.protocolId)!!.defaultPort, driver.controlPorts.first().port)
        }
    }

    /** What is sent must be what the profile says, and must read back as the same command. */
    @Test fun infraredCodesAreConsistent() {
        val catalog = catalog()
        catalog.irProfiles.forEach { profile ->
            catalog.commandSet(profile.commandSetId)!!.commands.forEach { command ->
                val where = "${profile.id}/${command.id}"
                val signal = IrPayload.parse(command.payload)
                assertEquals(where, profile.carrierHz, signal.carrierHz)
                assertTrue(where, command.payload.substringBefore('@') in IrProtocol.decodeAll(signal.pattern))
            }
        }
    }

    /** Sony publishes the same codes for its network control, as Base64 of the infrared device and command. */
    @Test fun sonyInfraredCodesMatchItsNetworkCodes() {
        val sets = catalog().commandSets.associateBy { it.id }
        val network = sets.getValue("sony-bravia-tv").commands.associate { it.id to it.payload }
        var compared = 0
        sets.getValue("ir-sony").commands.forEach { command ->
            val code = network[command.id]?.takeIf { it.startsWith("AAAA") } ?: return@forEach
            val bytes = java.util.Base64.getDecoder().decode(code)
            val published = (if (bytes[3].toInt() == 1) "sony12" else "sony15") + ":%02X:%02X".format(bytes[7], bytes[11])
            assertEquals(command.id, published, command.payload)
            compared++
        }
        assertTrue("$compared", compared > 15)
    }

    /** Every bundled button must be a command its protocol accepts; here it fails only because no device is there. */
    @Test fun everyBundledCommandIsUnderstood() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }
        val endpoint = LocalEndpoint(InetAddress.getLoopbackAddress(), closedPort)
        val credential = TvCredential(ClientIdentity.generate().encode(), macAddresses = listOf("02:00:00:00:00:01")).encode()
        val registry = ProtocolRegistry(waker = { _, _ -> }, bluetooth = { _, _, _ -> }, infrared = FakeBlaster())
        catalog().commandSets.forEach { set ->
            val device = registry.create(DeviceConnection(set.protocolId, endpoint, credential, "AA:BB:CC:DD:EE:FF")) {}
            set.commands.forEach { command ->
                val result = device.send(command.payload)
                val expected = result == CommandResult.Success || result == CommandResult.Failure("Could not reach the device")
                assertTrue("${set.id}/${command.id}: $result", expected)
            }
        }
    }

    @Test(expected = CatalogValidationException::class)
    fun brokenReferencesAreRejected() {
        CatalogParser.parse(
            """
            {"schemaVersion":2,"catalogVersion":1,
             "protocols":[{"id":"demo","name":"Demo","transport":"MOCK","description":"d"}],
             "categories":[{"id":"tv","name":"TV"}],
             "manufacturers":[{"id":"m","name":"M","models":[{"id":"x","name":"X","categoryId":"nope","protocolIds":["missing"]}]}],
             "commandSets":[]}
            """.trimIndent(),
        )
    }
}
