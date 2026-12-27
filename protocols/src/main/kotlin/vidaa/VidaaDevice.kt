package io.github.rakiir.universalremote.protocols.vidaa

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.PinnedTrust
import io.github.rakiir.universalremote.protocols.common.ConnectedDevice
import io.github.rakiir.universalremote.protocols.common.NotPairedException
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.common.TvRefusedException
import io.github.rakiir.universalremote.protocols.common.TvSession
import io.github.rakiir.universalremote.protocols.common.div
import io.github.rakiir.universalremote.protocols.common.items
import io.github.rakiir.universalremote.protocols.common.text
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Hisense TVs with VIDAA: MQTT to the broker inside the TV on port 36669, with
 * or without TLS depending on the model. Payloads are key names such as
 * `KEY_HOME`, or `source:HDMI 1` to select an input.
 *
 * Only TVs that accept the fixed login of the VIDAA protocol are supported. Newer
 * firmware wants credentials and a private key that belong to Hisense's own app;
 * those are not ours to redistribute.
 */
class VidaaDevice(
    private val endpoint: LocalEndpoint,
    private val credential: TvCredential,
    idleTimeoutMillis: Long = IDLE_TIMEOUT_MILLIS,
) : ConnectedDevice(idleTimeoutMillis) {

    override suspend fun handleOffline(payload: String): CommandResult? {
        require(KEY.matches(payload) || SOURCE.matches(payload)) { "Command must look like 'KEY_HOME' or 'source:HDMI 1'" }
        return null
    }

    override suspend fun open(): TvSession {
        val clientId = credential.secret ?: throw NotPairedException()
        val mqtt = connect(endpoint, PinnedTrust(credential.certificatePin), clientId)
        return object : TvSession {
            override val isOpen get() = mqtt.isOpen
            override fun close() = mqtt.close()
            override suspend fun deliver(payload: String) {
                val source = SOURCE.matchEntire(payload)?.groupValues?.get(1)
                if (source == null) mqtt.publish(tvTopic("remote_service", clientId, "sendkey"), payload) else selectSource(mqtt, clientId, source)
            }
        }
    }

    /** Source ids differ between models, so the TV is asked for its list first. */
    private suspend fun selectSource(mqtt: Mqtt, clientId: String, name: String) {
        mqtt.discardPending()
        mqtt.publish(tvTopic("ui_service", clientId, "sourcelist"), "")
        val reply = mqtt.receive(REPLY_TIMEOUT_MILLIS) { it == "/remoteapp/mobile/$clientId/ui_service/data/sourcelist" }
        val source = runCatching { Json.parseToJsonElement(reply.payload) }.getOrNull().items.firstOrNull {
            (it / "sourcename").text.equals(name, ignoreCase = true) || (it / "displayname").text.equals(name, ignoreCase = true)
        } ?: throw TvRefusedException("This TV has no input called '$name'")
        mqtt.publish(tvTopic("ui_service", clientId, "changesource"), buildJsonObject {
            put("sourceid", (source / "sourceid").text)
            put("sourcename", (source / "sourcename").text)
        }.toString())
    }

    internal companion object {
        const val DEFAULT_PORT = 36669
        private const val REPLY_TIMEOUT_MILLIS = 5_000L
        private val KEY = Regex("^KEY_[A-Z0-9_]{1,40}$")
        private val SOURCE = Regex("^source:([A-Za-z0-9 _-]{1,32})$")

        // The same on every TV of this generation, and published in many projects: a protocol constant, not a secret.
        private const val LOGIN_NAME = "hisenseservice"
        private const val LOGIN_WORD = "multimqttservice"

        fun tvTopic(service: String, clientId: String, action: String) = "/remoteapp/tv/$service/$clientId/actions/$action"

        suspend fun connect(endpoint: LocalEndpoint, trust: PinnedTrust, clientId: String): Mqtt =
            Mqtt.connect(endpoint, trust, clientId, LOGIN_NAME, LOGIN_WORD).also {
                try {
                    it.subscribe("/remoteapp/mobile/$clientId/#", "/remoteapp/mobile/broadcast/#")
                } catch (e: Throwable) {
                    it.close()
                    throw e
                }
            }
    }
}
