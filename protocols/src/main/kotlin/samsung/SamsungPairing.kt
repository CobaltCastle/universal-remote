package io.github.rakiir.universalremote.protocols.samsung

import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.core.net.PinnedTrust
import io.github.rakiir.universalremote.core.net.WakeOnLan
import io.github.rakiir.universalremote.protocols.common.PairingResult
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.common.TvRefusedException
import io.github.rakiir.universalremote.protocols.common.div
import io.github.rakiir.universalremote.protocols.common.parseObject
import io.github.rakiir.universalremote.protocols.common.text
import java.io.IOException
import java.net.InetAddress
import kotlinx.serialization.json.JsonElement

/** The TV shows a prompt and, once its owner allows this phone, issues a token. */
internal class SamsungPairing(
    private val http: LocalHttpClient,
    private val tlsPort: Int,
    private val plainPort: Int,
    private val approvalTimeoutMillis: Long,
) {
    suspend fun pair(address: InetAddress): PairingResult {
        val trust = PinnedTrust(null)
        val plain = LocalEndpoint(address, plainPort)
        val tls = LocalEndpoint(address, tlsPort, useTls = true)
        val info = deviceInfo(plain, null) ?: deviceInfo(tls, trust)
            ?: return PairingResult.Failed("No Samsung Smart TV answered at this address. Check that it is on. Only 2016 and later models are supported.")
        val model = (info / "device" / "modelName").text.orEmpty()
        if (model.getOrNull(4) in setOf('H', 'J')) {
            return PairingResult.Failed("Samsung TVs from 2014 and 2015 use a different protocol that is not supported yet")
        }
        val endpoint = if ((info / "device" / "TokenAuthSupport").text == "true") tls else plain
        val (socket, token) = SamsungDevice.connect(endpoint, null, trust, approvalTimeoutMillis)
        socket.close()
        if (endpoint.useTls && token == null) throw TvRefusedException("The TV did not issue an access token")
        val macs = listOfNotNull((info / "device" / "wifiMac").text).filter(WakeOnLan::isValidMac)
        return PairingResult.Paired(endpoint, TvCredential(token, if (endpoint.useTls) trust.seenPin else null, macs))
    }

    private suspend fun deviceInfo(endpoint: LocalEndpoint, trust: PinnedTrust?): JsonElement? = try {
        parseObject(http.request(endpoint, "GET", "/api/v2/", trust = trust).body)?.takeIf { it / "device" != null }
    } catch (_: IOException) {
        null
    }
}
