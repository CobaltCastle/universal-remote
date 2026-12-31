package io.github.rakiir.universalremote.protocols

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.rakiir.universalremote.core.ConnectionResult
import io.github.rakiir.universalremote.core.DeviceConnection
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.models.DeviceIdentifier
import io.github.rakiir.universalremote.models.IdentifierKind
import io.github.rakiir.universalremote.protocols.common.TvCredential
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

/** Checking a connection and asking a TV who it is, against pretend TVs. */
class IdentityAndConnectionTest {
    private val local = InetAddress.getLoopbackAddress()
    private val servers = mutableListOf<HttpServer>()
    private val requests = CopyOnWriteArrayList<String>()

    @After fun tearDown() = servers.forEach { it.stop(0) }

    private fun tv(answer: (HttpExchange) -> Pair<Int, String>): LocalEndpoint {
        val server = HttpServer.create(InetSocketAddress(local, 0), 0)
        server.createContext("/") { exchange ->
            requests += "${exchange.requestMethod} ${exchange.requestURI} key=${exchange.requestHeaders.getFirst("X-Auth-PSK")}"
            val (status, body) = answer(exchange)
            exchange.sendResponseHeaders(status, body.toByteArray().size.toLong().coerceAtLeast(1).let { if (body.isEmpty()) -1 else it })
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        servers += server
        return LocalEndpoint(local, server.address.port)
    }

    private fun id(kind: IdentifierKind, value: String) = DeviceIdentifier.of(kind, value)
    private fun connect(protocolId: String, endpoint: LocalEndpoint, credential: String? = null) =
        runBlocking { ProtocolRegistry().create(DeviceConnection(protocolId, endpoint, credential)) {}.connect() }

    @Test fun rokuTellsItsSerialNumber() = runBlocking {
        val roku = tv { 200 to "<device-info><serial-number>X001</serial-number><device-id>S1</device-id><vendor-name>TCL</vendor-name>" +
            "<wifi-mac>a0:b1:c2:d3:e4:f5</wifi-mac><ethernet-mac></ethernet-mac><user-device-name>Den</user-device-name><model-name>55S425</model-name></device-info>" }
        val identity = TvIdentityProbe().identify(Protocols.ROKU_ECP, roku, null)!!
        assertEquals(
            setOf(id(IdentifierKind.SERIAL_NUMBER, "x001"), id(IdentifierKind.MANUFACTURER_ID, "s1"), id(IdentifierKind.MAC, "a0b1c2d3e4f5")),
            identity.identifiers,
        )
        assertEquals(listOf("Den", "TCL", "55S425"), listOf(identity.name, identity.manufacturer, identity.model))
        assertEquals(ConnectionResult.Connected, connect(Protocols.ROKU_ECP, roku))
    }

    @Test fun samsungTellsItsDeviceId() = runBlocking {
        val info = tv { 200 to """{"device":{"duid":"uuid:9f00","wifiMac":"none","modelName":"QN55Q80AAFXZA","name":"[TV] Den"}}""" }
        val identity = TvIdentityProbe(samsungInfoPort = info.port).identify(Protocols.SAMSUNG_TIZEN, LocalEndpoint(local, 8002, true), null)!!
        assertEquals(setOf(id(IdentifierKind.MANUFACTURER_ID, "9f00")), identity.identifiers)
        assertEquals("QN55Q80AAFXZA", identity.model)
    }

    /** Sony has no serial number for strangers, so its UPnP description has to do. The key is never sent. */
    @Test fun sonyIsRecognisedByItsDescription() = runBlocking {
        val sony = tv { exchange ->
            if (exchange.requestURI.path == "/dd.xml") 200 to "<root><device><friendlyName>BRAVIA</friendlyName><UDN>uuid:abc</UDN></device></root>"
            else 200 to """{"result":[{"modelName":"KD-55X80J"}],"id":1}"""
        }
        val identity = TvIdentityProbe().identify(Protocols.SONY_BRAVIA, sony, "${sony.port}/dd.xml")!!
        assertEquals(setOf(id(IdentifierKind.UPNP_UDN, "uuid:abc")), identity.identifiers)
        assertEquals("KD-55X80J", identity.model)
        assertTrue(requests.toString(), requests.all { it.endsWith("key=null") })
        val without = TvIdentityProbe().identify(Protocols.SONY_BRAVIA, sony, null)!!
        assertTrue(without.identifiers.isEmpty())
    }

    @Test fun whoDoesNotAnswerIsUnknown() = runBlocking {
        val closed = LocalEndpoint(local, ServerSocket(0).use { it.localPort })
        listOf(Protocols.ROKU_ECP, Protocols.SONY_BRAVIA, Protocols.VIZIO_SMARTCAST, Protocols.LG_WEBOS).forEach {
            assertNull(it, TvIdentityProbe().identify(it, closed, "${closed.port}/x.xml"))
        }
    }

    @Test fun connectingTellsPairingProblemsFromOthers() {
        val sony = tv { exchange ->
            if (exchange.requestHeaders.getFirst("X-Auth-PSK") == "right") 200 to """{"result":[{}],"id":1}""" else 200 to """{"error":[403,"Forbidden"],"id":1}"""
        }
        assertEquals(ConnectionResult.Connected, connect(Protocols.SONY_BRAVIA, sony, TvCredential("right").encode()))
        assertTrue(connect(Protocols.SONY_BRAVIA, sony, TvCredential("wrong").encode()) is ConnectionResult.NeedsPairing)
        assertTrue(connect(Protocols.SONY_BRAVIA, sony) is ConnectionResult.NeedsPairing)
        assertTrue(connect(Protocols.ROKU_ECP, tv { 403 to "" }) is ConnectionResult.Failed)
        val closed = LocalEndpoint(local, ServerSocket(0).use { it.localPort })
        assertTrue(connect(Protocols.ROKU_ECP, closed) is ConnectionResult.Failed)
        assertTrue(connect(Protocols.GENERIC_HTTP, closed) is ConnectionResult.Failed)
        assertTrue(connect(Protocols.LG_WEBOS, closed, TvCredential("key").encode()) is ConnectionResult.Failed)
        val before = requests.size
        assertEquals("nothing is requested from an unknown API", ConnectionResult.Unverified, connect(Protocols.GENERIC_HTTP, sony))
        assertEquals(before, requests.size)
    }

    @Test fun sonyTellsWhichButtonsItKnows() = runBlocking {
        val sony = tv { 200 to """{"result":[{"bundled":true},[{"name":"PowerOff","value":"AAAAAQAAAAEAAAAvAw=="},{"name":"x","value":"bad"}]],"id":10}""" }
        val device = ProtocolRegistry().create(DeviceConnection(Protocols.SONY_BRAVIA, sony, TvCredential("k").encode())) {}
        assertEquals(setOf("AAAAAQAAAAEAAAAvAw==", "power:on", "power:off", "power:toggle"), device.getCapabilities().supportedPayloads)
    }
}
