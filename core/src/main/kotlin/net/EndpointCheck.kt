package io.github.rakiir.universalremote.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

enum class PortState {
    OPEN,
    /** The device is there, but nothing listens on this port. */
    CLOSED,
    /** No answer: the device is off, at another address, or the phone may not use the local network. */
    SILENT,
}

/**
 * Checks whether one device listens on the few ports a protocol uses. It looks
 * only at an address that the user typed or that answered a search; there is
 * deliberately no way to check a range of addresses.
 */
class EndpointCheck(private val timeoutMillis: Int = 1_500) {
    suspend fun check(address: InetAddress, port: Int): PortState = withContext(Dispatchers.IO) {
        LocalNetworkPolicy.requireLocal(address)
        try {
            Socket().use { it.connect(InetSocketAddress(address, port), timeoutMillis) }
            PortState.OPEN
        } catch (e: ConnectException) {
            // An unreachable network is reported with the same exception.
            if (e.message?.contains("refused", ignoreCase = true) == true) PortState.CLOSED else PortState.SILENT
        } catch (_: IOException) {
            PortState.SILENT
        }
    }

    suspend fun check(address: InetAddress, ports: Collection<Int>): Map<Int, PortState> {
        require(ports.size <= MAX_PORTS) { "Too many ports" }
        return coroutineScope { ports.distinct().map { async { it to check(address, it) } }.awaitAll().toMap() }
    }

    private companion object {
        const val MAX_PORTS = 24
    }
}
