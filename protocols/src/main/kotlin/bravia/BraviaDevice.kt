package io.github.rakiir.universalremote.protocols.bravia

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.ConnectionResult
import io.github.rakiir.universalremote.core.RemoteDevice
import io.github.rakiir.universalremote.core.net.HttpResult
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.models.DeviceCapabilities
import io.github.rakiir.universalremote.protocols.common.NotPairedException
import io.github.rakiir.universalremote.protocols.common.POWER_OFF
import io.github.rakiir.universalremote.protocols.common.POWER_ON
import io.github.rakiir.universalremote.protocols.common.POWER_TOGGLE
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
 * Sony BRAVIA TVs, using Sony's documented local IP control: IRCC-IP for remote
 * buttons and the REST API for power, authenticated with the pre-shared key the
 * owner sets on the TV. Payloads are IRCC codes (Base64) from Sony's
 * documentation, `power:on`, `power:off` or `power:toggle`.
 */
class BraviaDevice(
    private val endpoint: LocalEndpoint,
    private val http: LocalHttpClient,
    private val credential: TvCredential,
) : RemoteDevice {

    override suspend fun send(payload: String): CommandResult = safely {
        val key = key()
        when (payload) {
            POWER_ON, POWER_OFF -> setPower(key, payload == POWER_ON)
            POWER_TOGGLE -> setPower(key, on = (call(http, endpoint, key, "system", "getPowerStatus") / "status").text != "active")
            else -> {
                require(IRCC.matches(payload)) { "Invalid Sony IRCC code" }
                sendIrcc(key, payload)
            }
        }
        CommandResult.Success
    }

    /** Needs the key, so it also shows whether the TV still accepts it. */
    override suspend fun connect(): ConnectionResult = connecting { call(http, endpoint, key(), "system", "getSystemInformation") }

    /** The TV lists the buttons it knows. Older ones do not answer; then all are offered. */
    override suspend fun getCapabilities(): DeviceCapabilities {
        val codes = runCatching { results(http, endpoint, key(), "system", "getRemoteControllerInfo") }.getOrDefault(emptyList())
            .flatMap { it.items }.mapNotNull { (it / "value").text }.filter(IRCC::matches).toSet()
        return if (codes.isEmpty()) DeviceCapabilities.UNKNOWN else DeviceCapabilities(emptySet(), codes + POWER_ON + POWER_OFF + POWER_TOGGLE)
    }

    private fun key() = credential.secret ?: throw NotPairedException()

    private suspend fun setPower(key: String, on: Boolean) {
        call(http, endpoint, key, "system", "setPowerStatus", buildJsonObject { put("status", on) })
    }

    private suspend fun sendIrcc(key: String, code: String) {
        // The path is case-sensitive, and TV generations disagree on the case.
        var result = postIrcc("/sony/ircc", key, code)
        if (result.status == 404) result = postIrcc("/sony/IRCC", key, code)
        when {
            result.isSuccess -> Unit
            result.status == 401 || result.status == 403 -> throw NotPairedException(WRONG_KEY)
            // The TV answers a key it cannot use right now with a SOAP fault.
            result.status == 500 -> throw TvRefusedException("The TV cannot use this button right now. It may be switched off.")
            else -> throw TvRefusedException("The TV answered HTTP ${result.status}")
        }
    }

    private suspend fun postIrcc(path: String, key: String, code: String): HttpResult = http.request(
        endpoint, "POST", path,
        body = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" """ +
            """s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>""" +
            """<u:X_SendIRCC xmlns:u="urn:schemas-sony-com:service:IRCC:1"><IRCCCode>$code</IRCCCode></u:X_SendIRCC>""" +
            "</s:Body></s:Envelope>",
        headers = mapOf(
            "Content-Type" to "text/xml; charset=UTF-8",
            "SOAPACTION" to "\"urn:schemas-sony-com:service:IRCC:1#X_SendIRCC\"",
            PSK_HEADER to key,
        ),
    )

    companion object {
        const val DEFAULT_PORT = 80
        internal const val WRONG_KEY = "The TV rejected the pre-shared key. Check the key in the TV's IP control settings and pair again."
        private const val PSK_HEADER = "X-Auth-PSK"
        private val IRCC = Regex("""^AAAA[A-Za-z0-9+/]{12,20}={0,2}$""")

        /** Calls a method of the REST API and returns the first element of its result. */
        internal suspend fun call(
            http: LocalHttpClient,
            endpoint: LocalEndpoint,
            key: String,
            service: String,
            method: String,
            params: JsonObject? = null,
        ): JsonElement? = results(http, endpoint, key, service, method, params).firstOrNull()

        private suspend fun results(
            http: LocalHttpClient,
            endpoint: LocalEndpoint,
            key: String,
            service: String,
            method: String,
            params: JsonObject? = null,
        ): List<JsonElement> {
            require(key.isNotEmpty() && key.all { it in ' '..'~' }) { "The pre-shared key may only contain letters, digits and symbols" }
            val body = buildJsonObject {
                put("method", method)
                put("id", 1)
                putJsonArray("params") { params?.let { p -> addJsonObject { p.forEach { (k, v) -> put(k, v) } } } }
                put("version", "1.0")
            }.toString()
            val result = http.request(
                endpoint, "POST", "/sony/$service", body,
                headers = mapOf("Content-Type" to "application/json; charset=UTF-8", PSK_HEADER to key),
            )
            val reply = parseObject(result.body)
            val error = (reply / "error").items
            val code = error.firstOrNull().text?.toIntOrNull() ?: result.status
            return when {
                code == 401 || code == 403 -> throw NotPairedException(WRONG_KEY)
                error.isNotEmpty() -> throw TvRefusedException("The TV refused the command: ${error.getOrNull(1).text ?: code}")
                !result.isSuccess || reply == null -> throw TvRefusedException("The TV answered HTTP ${result.status}")
                else -> (reply / "result").items
            }
        }
    }
}
