package io.github.rakiir.universalremote.protocols.smartcast

import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.core.net.PinnedTrust
import io.github.rakiir.universalremote.protocols.common.PairingResult
import io.github.rakiir.universalremote.protocols.common.REMOTE_NAME
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.common.TvRefusedException
import io.github.rakiir.universalremote.protocols.common.div
import io.github.rakiir.universalremote.protocols.common.pairing
import io.github.rakiir.universalremote.protocols.common.text
import java.io.IOException
import java.net.InetAddress
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The TV shows a PIN and exchanges it for a token. */
internal class SmartCastPairing(private val http: LocalHttpClient, private val ports: List<Int>) {
    suspend fun start(address: InetAddress): PairingResult {
        val deviceId = UUID.randomUUID().toString()
        val identity = buildJsonObject {
            put("DEVICE_ID", deviceId)
            put("DEVICE_NAME", REMOTE_NAME)
        }
        var unreachable: IOException? = null
        for (port in ports) {
            val endpoint = LocalEndpoint(address, port, useTls = true)
            val trust = PinnedTrust(null)
            val reply = try {
                SmartCastDevice.call(http, endpoint, trust, null, "PUT", "/pairing/start", identity)
            } catch (e: IOException) {
                unreachable = e
                continue
            }
            val item = reply / "item"
            return Challenge(
                endpoint, trust, identity,
                challengeType = item / "challenge_type" ?: throw TvRefusedException("The TV did not start pairing"),
                requestToken = item / "pairing_req_token" ?: throw TvRefusedException("The TV did not start pairing"),
            )
        }
        throw unreachable ?: IOException("No port to try")
    }

    private inner class Challenge(
        private val endpoint: LocalEndpoint,
        private val trust: PinnedTrust,
        private val identity: JsonObject,
        private val challengeType: JsonElement,
        private val requestToken: JsonElement,
    ) : PairingResult.PinRequired() {
        override suspend fun finish(pin: String): PairingResult = pairing {
            require(pin.isNotBlank() && pin.trim().all(Char::isDigit)) { "Enter the PIN shown on the TV" }
            val reply = SmartCastDevice.call(http, endpoint, trust, null, "PUT", "/pairing/pair", buildJsonObject {
                put("DEVICE_ID", identity.getValue("DEVICE_ID"))
                put("CHALLENGE_TYPE", challengeType)
                put("PAIRING_REQ_TOKEN", requestToken)
                put("RESPONSE_VALUE", pin.trim())
            })
            val token = (reply / "item" / "auth_token").text ?: throw TvRefusedException("The TV did not complete pairing")
            PairingResult.Paired(endpoint, TvCredential(token, trust.seenPin))
        }

        /** Without this the TV refuses new pairings for a while. */
        override suspend fun cancel() = withContext(NonCancellable) {
            runCatching { SmartCastDevice.call(http, endpoint, trust, null, "PUT", "/pairing/cancel", identity) }
            Unit
        }
    }
}
