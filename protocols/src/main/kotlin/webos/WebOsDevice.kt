package io.github.rakiir.universalremote.protocols.webos

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalWebSocket
import io.github.rakiir.universalremote.core.net.PinnedTrust
import io.github.rakiir.universalremote.core.net.Waker
import io.github.rakiir.universalremote.protocols.common.ConnectedDevice
import io.github.rakiir.universalremote.protocols.common.NotPairedException
import io.github.rakiir.universalremote.protocols.common.POWER_ON
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.common.TvRefusedException
import io.github.rakiir.universalremote.protocols.common.TvSession
import io.github.rakiir.universalremote.protocols.common.div
import io.github.rakiir.universalremote.protocols.common.parseObject
import io.github.rakiir.universalremote.protocols.common.text
import io.github.rakiir.universalremote.protocols.common.wakeTv
import java.io.Closeable
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * LG TVs with webOS: SSAP, JSON over a WebSocket on port 3001 (TLS) or 3000
 * (older models). Payloads are:
 * - `button:NAME` for a remote button, for example `button:VOLUMEUP`
 * - `ssap://service/method` with optional JSON after a space, for example
 *   `ssap://tv/switchInput {"inputId":"HDMI_1"}`
 * - `power:on` to wake the TV
 */
class WebOsDevice(
    private val endpoint: LocalEndpoint,
    private val credential: TvCredential,
    private val waker: Waker,
    idleTimeoutMillis: Long = IDLE_TIMEOUT_MILLIS,
    private val onNewCredential: suspend (TvCredential) -> Unit = {},
) : ConnectedDevice(idleTimeoutMillis) {

    override suspend fun handleOffline(payload: String): CommandResult? {
        if (payload == POWER_ON) return wakeTv(waker, credential, endpoint)
        Command.parse(payload)
        return null
    }

    override suspend fun open(): TvSession {
        val key = credential.secret ?: throw NotPairedException()
        val trust = PinnedTrust(credential.certificatePin)
        val client = SsapClient.connect(endpoint, trust)
        try {
            val newKey = client.register(key, promptTimeoutMillis = null)
            if (newKey != key) onNewCredential(credential.copy(secret = newKey))
        } catch (e: Throwable) {
            client.close()
            throw e
        }
        return Session(client, trust)
    }

    private inner class Session(private val client: SsapClient, private val trust: PinnedTrust) : TvSession {
        private var buttons: LocalWebSocket? = null
        override val isOpen get() = client.isOpen && buttons?.isOpen != false

        override suspend fun deliver(payload: String) {
            when (val command = Command.parse(payload)) {
                is Command.Button -> buttonSocket().send("type:button\nname:${command.name}\n\n")
                is Command.Request ->
                    // A TV that is switching off often drops the connection instead of answering.
                    if (command.uri == TURN_OFF) client.post(command.uri, command.body) else client.request(command.uri, command.body)
            }
        }

        private suspend fun buttonSocket(): LocalWebSocket = buttons ?: run {
            val reply = client.request("ssap://com.webos.service.networkinput/getPointerInputSocket", null)
            val uri = (reply / "socketPath").text?.let { runCatching { URI(it) }.getOrNull() }
                ?: throw IOException("The TV did not open its button channel")
            // Only port and path are taken from the reply: the connection always goes to the paired TV.
            val tls = uri.scheme == "wss"
            val port = uri.port.takeIf { it > 0 } ?: endpoint.port
            LocalWebSocket.connect(LocalEndpoint(endpoint.address, port, tls), uri.rawPath, trust).also { buttons = it }
        }

        override fun close() {
            buttons?.close()
            client.close()
        }
    }

    internal sealed interface Command {
        data class Button(val name: String) : Command
        data class Request(val uri: String, val body: JsonObject?) : Command

        companion object {
            private val BUTTON = Regex("""^button:([A-Z0-9_]{1,32})$""")
            private val URI_PATTERN = Regex("""^ssap://[A-Za-z0-9._/-]{1,120}$""")

            fun parse(payload: String): Command {
                BUTTON.matchEntire(payload)?.let { return Button(it.groupValues[1]) }
                val uri = payload.substringBefore(' ')
                require(URI_PATTERN.matches(uri)) { "Command must look like 'button:HOME' or 'ssap://…'" }
                val body = payload.substringAfter(' ', "").trim()
                return Request(uri, if (body.isEmpty()) null else requireNotNull(parseObject(body)) { "Invalid JSON after the ssap address" })
            }
        }
    }

    companion object {
        const val TLS_PORT = 3001
        const val PLAIN_PORT = 3000
        private const val TURN_OFF = "ssap://system/turnOff"
    }
}

/** One SSAP connection: registration plus request/response matching. */
internal class SsapClient private constructor(private val socket: LocalWebSocket) : Closeable {
    private var nextId = 0
    val isOpen get() = socket.isOpen

    /**
     * Registers with the TV and returns the client key. With a null
     * [promptTimeoutMillis] a TV that wants to ask its owner again counts as not paired.
     */
    suspend fun register(clientKey: String?, promptTimeoutMillis: Long?): String {
        var signed = true
        sendRegistration(clientKey, signed)
        var timeout = REPLY_TIMEOUT_MILLIS
        while (true) {
            val message = parseObject(socket.receive(timeout))
            if ((message / "id").text != REGISTER_ID) continue
            when ((message / "type").text) {
                "registered" -> return (message / "payload" / "client-key").text ?: clientKey ?: throw NotPairedException()
                "response" -> if ((message / "payload" / "pairingType").text != null) {
                    timeout = promptTimeoutMillis ?: throw NotPairedException(NotPairedException.ACCESS_WITHDRAWN)
                }
                "error" -> {
                    // Newer firmware rejects the signed manifest that older firmware needs. Once the
                    // prompt is up, an error means the owner declined.
                    if (!signed || timeout != REPLY_TIMEOUT_MILLIS) throw NotPairedException("The TV declined the request")
                    signed = false
                    sendRegistration(clientKey, signed)
                }
            }
        }
    }

    private suspend fun sendRegistration(clientKey: String?, signed: Boolean) =
        socket.send(WebOsRegistration.message(REGISTER_ID, clientKey, signed).toString())

    suspend fun post(uri: String, body: JsonObject?): String {
        val id = "request_${nextId++}"
        socket.send(buildJsonObject {
            put("id", id)
            put("type", "request")
            put("uri", uri)
            put("payload", body ?: JsonObject(emptyMap()))
        }.toString())
        return id
    }

    suspend fun request(uri: String, body: JsonObject?): JsonElement? {
        socket.discardPending()
        val id = post(uri, body)
        while (true) {
            val message = parseObject(socket.receive(REPLY_TIMEOUT_MILLIS))
            if ((message / "id").text != id) continue
            val payload = message / "payload"
            if ((message / "type").text == "error" || (payload / "returnValue").text == "false") {
                val reason = (message / "error").text ?: (payload / "errorText").text ?: "unknown error"
                throw TvRefusedException("The TV refused the command: $reason")
            }
            return payload
        }
    }

    suspend fun macAddresses(): List<String> = try {
        val info = request("ssap://com.webos.service.connectionmanager/getinfo", null)
        listOf("wiredInfo", "wifiInfo").mapNotNull { (info / it / "macAddress").text }
    } catch (_: TvRefusedException) {
        emptyList()
    } catch (_: SocketTimeoutException) {
        emptyList()
    }

    override fun close() = socket.close()

    companion object {
        private const val REGISTER_ID = "register_0"
        private const val REPLY_TIMEOUT_MILLIS = 8_000L

        suspend fun connect(endpoint: LocalEndpoint, trust: PinnedTrust) =
            SsapClient(LocalWebSocket.connect(endpoint, "/", trust))
    }
}
