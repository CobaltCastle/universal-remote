package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.core.discovery.Ssdp
import io.github.rakiir.universalremote.core.discovery.UpnpDescriptionParser
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.core.net.LocalNetworkPolicy
import io.github.rakiir.universalremote.models.DiscoveredDevice
import io.github.rakiir.universalremote.models.catalog.DiscoveryMethod
import io.github.rakiir.universalremote.models.catalog.ProtocolDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** A service announced with mDNS / DNS-SD. */
data class MdnsService(val name: String, val address: InetAddress, val port: Int)

/** Browses for a DNS-SD service type. The app implements it with Android's NsdManager. */
fun interface MdnsBrowser {
    fun browse(serviceType: String, timeoutMillis: Long): Flow<MdnsService>
}

/**
 * Finds devices on the local network with SSDP and mDNS/DNS-SD only. There is
 * no cloud lookup. Discovery runs only while the user has the discovery
 * screen open; nothing runs in the background.
 */
class DeviceDiscovery(
    private val http: LocalHttpClient,
    private val mdns: MdnsBrowser,
) {
    /** Searches for every protocol that declares how it can be discovered. A device is reported once per protocol. */
    fun discover(protocols: List<ProtocolDefinition>, timeoutMillis: Long = 4_000): Flow<DiscoveredDevice> = channelFlow {
        for (protocol in protocols) for (hint in protocol.discovery) launch {
            when (hint.method) {
                DiscoveryMethod.SSDP -> ssdp(protocol, hint.value, hint.manufacturer, timeoutMillis)
                DiscoveryMethod.MDNS -> mdns(protocol, hint.value, timeoutMillis)
            }.collect { send(it) }
        }
    }

    private fun mdns(protocol: ProtocolDefinition, serviceType: String, timeoutMillis: Long): Flow<DiscoveredDevice> = channelFlow {
        mdns.browse(serviceType, timeoutMillis).collect { service ->
            if (LocalNetworkPolicy.isLocalAddress(service.address)) {
                send(device(protocol, DiscoveryMethod.MDNS, service.address, service.port, service.name))
            }
        }
    }

    private fun ssdp(
        protocol: ProtocolDefinition,
        searchTarget: String,
        manufacturer: String?,
        timeoutMillis: Long,
    ): Flow<DiscoveredDevice> = channelFlow {
        DatagramSocket().use { socket ->
            socket.soTimeout = 500
            val request = Ssdp.searchRequest(searchTarget).toByteArray()
            val group = InetAddress.getByName(Ssdp.MULTICAST_ADDRESS)
            repeat(2) { socket.send(DatagramPacket(request, request.size, group, Ssdp.PORT)) }
            val seen = mutableSetOf<String>()
            val deadline = System.currentTimeMillis() + timeoutMillis
            val buffer = ByteArray(2048)
            while (isActive && System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                val response = Ssdp.parseResponse(String(packet.data, 0, packet.length), packet.address) ?: continue
                if (!seen.add(response.usn)) continue
                val port = response.location?.port?.takeIf { it > 0 } ?: continue
                val description = response.location?.let { loc ->
                    runCatching {
                        val endpoint = LocalEndpoint(response.sender, port, loc.scheme == "https")
                        val path = (loc.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (loc.rawQuery?.let { "?$it" } ?: "")
                        UpnpDescriptionParser.parse(http.request(endpoint, "GET", path).body)
                    }.getOrNull()
                }
                if (manufacturer != null && description?.manufacturer?.startsWith(manufacturer, ignoreCase = true) != true) continue
                send(
                    device(
                        protocol, DiscoveryMethod.SSDP, response.sender, port,
                        name = description?.friendlyName ?: response.sender.hostAddress.orEmpty(),
                        manufacturer = description?.manufacturer,
                        model = description?.modelName,
                    ),
                )
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun device(
        protocol: ProtocolDefinition,
        method: DiscoveryMethod,
        address: InetAddress,
        announcedPort: Int,
        name: String,
        manufacturer: String? = null,
        model: String? = null,
    ) = DiscoveredDevice(
        // A TV can answer several searches; it should still be listed once.
        key = "${protocol.id}@${address.hostAddress}" + if (protocol.requiresCredentials) "" else ":$announcedPort",
        method = method,
        protocolId = protocol.id,
        address = address,
        // For paired TVs the announcement names another service's port; pairing finds the right one.
        port = protocol.defaultPort?.takeIf { protocol.requiresCredentials } ?: announcedPort,
        name = name,
        manufacturer = manufacturer,
        model = model,
    )
}
