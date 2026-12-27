package io.github.rakiir.universalremote.protocols.webos

import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.PinnedTrust
import io.github.rakiir.universalremote.core.net.WakeOnLan
import io.github.rakiir.universalremote.protocols.common.PairingResult
import io.github.rakiir.universalremote.protocols.common.TvCredential
import java.io.IOException
import java.net.InetAddress

/** The TV shows a prompt and, once its owner allows this phone, issues a client key. */
internal class WebOsPairing(
    private val tlsPort: Int,
    private val plainPort: Int,
    private val approvalTimeoutMillis: Long,
) {
    suspend fun pair(address: InetAddress): PairingResult {
        val trust = PinnedTrust(null)
        var endpoint = LocalEndpoint(address, tlsPort, useTls = true)
        val client = try {
            SsapClient.connect(endpoint, trust)
        } catch (_: IOException) {
            // Models from before the encrypted port existed.
            endpoint = LocalEndpoint(address, plainPort)
            SsapClient.connect(endpoint, trust)
        }
        return client.use {
            val key = it.register(null, approvalTimeoutMillis)
            val macs = it.macAddresses().filter(WakeOnLan::isValidMac)
            PairingResult.Paired(endpoint, TvCredential(key, if (endpoint.useTls) trust.seenPin else null, macs))
        }
    }
}
