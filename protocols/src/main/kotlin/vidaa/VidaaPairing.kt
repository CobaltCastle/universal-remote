package io.github.rakiir.universalremote.protocols.vidaa

import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.PinnedTrust
import io.github.rakiir.universalremote.protocols.common.PairingResult
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.common.TvRefusedException
import io.github.rakiir.universalremote.protocols.common.div
import io.github.rakiir.universalremote.protocols.common.pairing
import io.github.rakiir.universalremote.protocols.common.parseObject
import io.github.rakiir.universalremote.protocols.common.text
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom
import javax.net.ssl.SSLException

/** The TV shows a four-digit code and then remembers this phone by a random id made for this pairing. */
internal class VidaaPairing(private val port: Int) {

    suspend fun start(address: InetAddress): PairingResult {
        val clientId = newClientId()
        val trust = PinnedTrust(null)
        val encrypted = LocalEndpoint(address, port, useTls = true)
        val plain = LocalEndpoint(address, port)
        val (endpoint, mqtt) = try {
            encrypted to VidaaDevice.connect(encrypted, trust, clientId)
        } catch (_: MqttRefusedException) {
            return UNSUPPORTED
        } catch (tls: IOException) {
            if (tls is java.net.ConnectException || tls is java.net.NoRouteToHostException) throw tls
            // Older models speak MQTT on the same port without TLS.
            try {
                plain to VidaaDevice.connect(plain, trust, clientId)
            } catch (_: MqttRefusedException) {
                return UNSUPPORTED
            } catch (e: IOException) {
                // The TV speaks TLS but wants the certificate of Hisense's own app. With TLS 1.3 it says so only
                // after our side of the handshake is done, so depending on timing this is an alert, a reset or a
                // closed connection. Silence is something else.
                val closedAfterHandshake = trust.seenPin != null && tls !is SocketTimeoutException
                if (closedAfterHandshake || tls.cause is SSLException || tls.cause is EOFException) return UNSUPPORTED
                throw e
            }
        }
        try {
            mqtt.publish(VidaaDevice.tvTopic("ui_service", clientId, "gettvstate"), "")
            val authentication = "/remoteapp/mobile/$clientId/ui_service/data/authentication"
            val reply = mqtt.receive(PROMPT_TIMEOUT_MILLIS) { it == authentication || it.endsWith("/ui_service/state") }
            if (reply.topic == authentication) return Challenge(endpoint, trust, clientId, mqtt)
            // The TV answered without asking for a code: this model lets everyone in.
            mqtt.close()
            return paired(endpoint, trust, clientId)
        } catch (e: SocketTimeoutException) {
            mqtt.close()
            throw TvRefusedException("The TV answered but did not show a code. Turn it fully on and try again.")
        } catch (e: Throwable) {
            mqtt.close()
            throw e
        }
    }

    private fun paired(endpoint: LocalEndpoint, trust: PinnedTrust, clientId: String) =
        PairingResult.Paired(endpoint, TvCredential(clientId, if (endpoint.useTls) trust.seenPin else null))

    private inner class Challenge(
        private val endpoint: LocalEndpoint,
        private val trust: PinnedTrust,
        private val clientId: String,
        private val mqtt: Mqtt,
    ) : PairingResult.PinRequired() {
        override suspend fun finish(pin: String): PairingResult = pairing {
            require(pin.isNotBlank() && pin.trim().all(Char::isDigit)) { "Enter the code shown on the TV" }
            mqtt.discardPending()
            mqtt.publish(VidaaDevice.tvTopic("ui_service", clientId, "authenticationcode"),
                buildJsonObject { put("authNum", pin.trim()) }.toString())
            val reply = mqtt.receive(PROMPT_TIMEOUT_MILLIS) { it == "/remoteapp/mobile/$clientId/ui_service/data/authenticationcode" }
            if ((parseObject(reply.payload) / "result").text != "1") throw TvRefusedException("That code does not match. Try again.")
            mqtt.close()
            paired(endpoint, trust, clientId)
        }

        override suspend fun cancel() = mqtt.close()
    }

    /** Shaped like the ids the TV expects, a MAC address with a suffix, but random. */
    private fun newClientId(): String =
        ByteArray(6).also(SecureRandom()::nextBytes).joinToString(":", postfix = "\$normal") { "%02X".format(it) }

    private companion object {
        const val PROMPT_TIMEOUT_MILLIS = 10_000L
        val UNSUPPORTED = PairingResult.Failed(
            "This TV's firmware only accepts Hisense's own app. If it is a Google TV, Roku TV or Fire TV, choose that type instead.",
        )
    }
}
