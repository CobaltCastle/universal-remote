package io.github.rakiir.universalremote.protocols.smartcast

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.ConnectionResult
import io.github.rakiir.universalremote.core.RemoteDevice
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.core.net.PinnedTrust
import io.github.rakiir.universalremote.protocols.common.NotPairedException
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.common.TvRefusedException
import io.github.rakiir.universalremote.protocols.common.connecting
import io.github.rakiir.universalremote.protocols.common.div
import io.github.rakiir.universalremote.protocols.common.items
import io.github.rakiir.universalremote.protocols.common.parseObject
import io.github.rakiir.universalremote.protocols.common.safely
import io.github.rakiir.universalremote.protocols.common.text
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Vizio SmartCast TVs (2016 and later): JSON over HTTPS on port 7345 (9000 on
 * the oldest firmware) with a token issued by PIN pairing. Payloads are
 * `codeset,code` for a remote key, for example `5,1` for volume up, or
 * `input:hdmi1` to select an input.
 */
class SmartCastDevice(
    private val endpoint: LocalEndpoint,
    private val http: LocalHttpClient,
    private val credential: TvCredential,
) : RemoteDevice {
    private val trust = PinnedTrust(credential.certificatePin)

    override suspend fun send(payload: String): CommandResult = safely {
        val key = KEY.matchEntire(payload)
        val input = INPUT.matchEntire(payload)
        when {
            key != null -> pressKey(key.groupValues[1].toInt(), key.groupValues[2].toInt())
            input != null -> selectInput(input.groupValues[1])
            else -> throw IllegalArgumentException("Command must look like '5,1' or 'input:hdmi1'")
        }
        CommandResult.Success
    }

    override suspend fun connect(): ConnectionResult = connecting { call("GET", "/state/device/power_mode") }

    private suspend fun pressKey(codeset: Int, code: Int) {
        call("PUT", "/key_command/", buildJsonObject {
            putJsonArray("KEYLIST") {
                addJsonObject {
                    put("CODESET", codeset)
                    put("CODE", code)
                    put("ACTION", "KEYPRESS")
                }
            }
        })
    }

    private suspend fun selectInput(id: String) {
        val target = (call("GET", INPUTS) / "items").items
            .firstOrNull { (it / "cname").text.equals(id, ignoreCase = true) }
            ?: throw TvRefusedException("This TV has no input called '$id'")
        // The TV expects the name shown on screen, which its owner may have changed.
        val name = (target / "value" / "name").text ?: (target / "name").text ?: id
        val current = (call("GET", "$INPUTS_ROOT/current_input") / "items").items.firstOrNull()
        val active = (current / "value").text ?: (current / "value" / "name").text
        // Selecting the input that is already active is an error on the TV.
        if (listOf(name, (target / "name").text, id).any { it.equals(active, ignoreCase = true) }) return
        call("PUT", "$INPUTS_ROOT/current_input", buildJsonObject {
            put("REQUEST", "MODIFY")
            put("VALUE", name)
            put("HASHVAL", (current / "hashval").text?.toLongOrNull() ?: 0)
        })
    }

    private suspend fun call(method: String, path: String, body: JsonObject? = null): JsonElement? =
        call(http, endpoint, trust, credential.secret ?: throw NotPairedException(), method, path, body)

    companion object {
        const val DEFAULT_PORT = 7345
        const val OLD_PORT = 9000
        private const val INPUTS_ROOT = "/menu_native/dynamic/tv_settings/devices"
        private const val INPUTS = "$INPUTS_ROOT/name_input"
        private const val READ_TIMEOUT_MILLIS = 10_000
        private val KEY = Regex("""^(\d{1,3}),(\d{1,3})$""")
        private val INPUT = Regex("""^input:([A-Za-z0-9_-]{1,32})$""")

        internal suspend fun call(
            http: LocalHttpClient,
            endpoint: LocalEndpoint,
            trust: PinnedTrust,
            token: String?,
            method: String,
            path: String,
            body: JsonObject? = null,
        ): JsonObject {
            val headers = buildMap {
                token?.let { put("AUTH", it) }
                if (body != null) put("Content-Type", "application/json")
            }
            val result = http.request(endpoint, method, path, body?.toString(), headers, trust, READ_TIMEOUT_MILLIS)
            val reply = parseObject(result.body)
            val status = (reply / "status" / "result").text?.lowercase()
            if (status == "success") return reply!!
            throw when {
                status == "requires_pairing" || status == "pairing_denied" || result.status in setOf(401, 403) ->
                    NotPairedException(NotPairedException.ACCESS_WITHDRAWN)
                status == "blocked" -> TvRefusedException("The TV is busy pairing with another device. Turn it off and on, then try again.")
                status != null -> TvRefusedException("The TV refused the command (${status.take(40)})")
                else -> TvRefusedException("The TV answered HTTP ${result.status}")
            }
        }
    }
}
