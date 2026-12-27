package io.github.rakiir.universalremote.protocols

import io.github.rakiir.universalremote.models.catalog.CatalogParser
import io.github.rakiir.universalremote.models.catalog.CatalogValidationException
import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.DeviceConnection
import io.github.rakiir.universalremote.core.net.ClientIdentity
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.protocols.common.TvCredential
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
    }

    /** Every bundled button must be a command its protocol accepts; here it fails only because no device is there. */
    @Test fun everyBundledCommandIsUnderstood() = runBlocking {
        val closedPort = ServerSocket(0).use { it.localPort }
        val endpoint = LocalEndpoint(InetAddress.getLoopbackAddress(), closedPort)
        val credential = TvCredential(ClientIdentity.generate().encode(), macAddresses = listOf("02:00:00:00:00:01")).encode()
        val registry = ProtocolRegistry(waker = { _, _ -> }, bluetooth = { _, _, _ -> })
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
            {"schemaVersion":1,"catalogVersion":1,
             "protocols":[{"id":"demo","name":"Demo","transport":"MOCK","description":"d"}],
             "categories":[{"id":"tv","name":"TV"}],
             "manufacturers":[{"id":"m","name":"M","models":[{"id":"x","name":"X","categoryId":"nope","protocolIds":["missing"]}]}],
             "commandSets":[]}
            """.trimIndent(),
        )
    }
}
