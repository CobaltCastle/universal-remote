package io.github.rakiir.universalremote.protocols.bravia

import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.protocols.common.PairingResult
import io.github.rakiir.universalremote.protocols.common.TvCredential
import java.net.InetAddress

/** The owner chooses a pre-shared key in the TV's settings; pairing checks that the TV accepts it. */
internal class BraviaPairing(private val http: LocalHttpClient, private val port: Int) {
    suspend fun pair(address: InetAddress, key: String): PairingResult {
        require(key.isNotEmpty()) { "Enter the pre-shared key you set on the TV" }
        val endpoint = LocalEndpoint(address, port)
        // Needs authentication, so it fails if the key is wrong.
        BraviaDevice.call(http, endpoint, key, "system", "getSystemInformation")
        return PairingResult.Paired(endpoint, TvCredential(key))
    }
}
