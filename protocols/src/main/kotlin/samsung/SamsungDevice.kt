package io.github.rakiir.universalremote.protocols.samsung

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalWebSocket
import io.github.rakiir.universalremote.core.net.PinnedTrust
import io.github.rakiir.universalremote.core.net.Waker
import io.github.rakiir.universalremote.protocols.common.ConnectedDevice
import io.github.rakiir.universalremote.protocols.common.NotPairedException
import io.github.rakiir.universalremote.protocols.common.POWER_ON
import io.github.rakiir.universalremote.protocols.common.REMOTE_NAME
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.common.TvSession
import io.github.rakiir.universalremote.protocols.common.div
import io.github.rakiir.universalremote.protocols.common.parseObject
import io.github.rakiir.universalremote.protocols.common.text
import io.github.rakiir.universalremote.protocols.common.wakeTv
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.Base64
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Samsung Smart TVs with Tizen (2016 and later): JSON over a WebSocket on port
 * 8002 (TLS, token issued after approval on the TV) or, for the first Tizen
 * models, port 8001 (the TV remembers the approval itself). Payloads are key
 * names such as `KEY_VOLUP`, or `power:on` to wake the TV. `KEY_POWER` switches a TV
 * that is on or in standby, and wakes one that no longer answers.
 */
class SamsungDevice(
    private val endpoint: LocalEndpoint,
    private val credential: TvCredential,
    private val waker: Waker,
    idleTimeoutMillis: Long = IDLE_TIMEOUT_MILLIS,
    private val onNewCredential: suspend (TvCredential) -> Unit = {},
) : ConnectedDevice(idleTimeoutMillis) {

    override suspend fun handleOffline(payload: String): CommandResult? {
        if (payload == POWER_ON) return wakeTv(waker, credential, endpoint)
        require(KEY.matches(payload)) { "Invalid Samsung key '$payload'" }
        return null
    }

    override suspend fun handleUnreachable(payload: String): CommandResult? =
        if (payload == "KEY_POWER") wakeTv(waker, credential, endpoint) else null

    override suspend fun open(): TvSession {
        val (socket, token) = connect(endpoint, credential.secret, PinnedTrust(credential.certificatePin), CONNECT_TIMEOUT_MILLIS)
        if (token != null && token != credential.secret) onNewCredential(credential.copy(secret = token))
        return object : TvSession {
            override val isOpen get() = socket.isOpen
            override suspend fun deliver(payload: String) = socket.send(keyMessage(payload))
            override fun close() = socket.close()
        }
    }

    companion object {
        const val TLS_PORT = 8002
        const val PLAIN_PORT = 8001
        private const val CONNECT_TIMEOUT_MILLIS = 8_000L
        private val KEY = Regex("""^KEY_[A-Z0-9_]{1,40}$""")

        internal fun keyMessage(key: String): String = buildJsonObject {
            put("method", "ms.remote.control")
            putJsonObject("params") {
                put("Cmd", "Click")
                put("DataOfCmd", key)
                put("Option", "false")
                put("TypeOfRemote", "SendRemoteKey")
            }
        }.toString()

        /** Connects and waits until the TV accepts this remote. Returns the token if the TV issued one. */
        internal suspend fun connect(
            endpoint: LocalEndpoint,
            token: String?,
            trust: PinnedTrust,
            timeoutMillis: Long,
        ): Pair<LocalWebSocket, String?> {
            val name = URLEncoder.encode(Base64.getEncoder().encodeToString(REMOTE_NAME.toByteArray()), "UTF-8")
            val query = "name=$name" + (token?.let { "&token=" + URLEncoder.encode(it, "UTF-8") } ?: "")
            val socket = LocalWebSocket.connect(endpoint, "/api/v2/channels/samsung.remote.control?$query", trust)
            try {
                val deadline = System.nanoTime() + timeoutMillis * 1_000_000
                while (true) {
                    val remaining = (deadline - System.nanoTime()) / 1_000_000
                    if (remaining <= 0) throw SocketTimeoutException("No answer from the TV")
                    val message = parseObject(socket.receive(remaining))
                    when ((message / "event").text) {
                        "ms.channel.connect" -> return socket to (message / "data" / "token").text
                        "ms.channel.unauthorized" -> throw NotPairedException(NotPairedException.ACCESS_WITHDRAWN)
                        "ms.channel.timeOut" -> throw SocketTimeoutException("Not approved on the TV in time")
                    }
                }
            } catch (e: Throwable) {
                socket.close()
                throw e
            }
        }
    }
}
