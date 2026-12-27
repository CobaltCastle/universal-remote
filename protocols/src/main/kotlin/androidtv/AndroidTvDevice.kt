package io.github.rakiir.universalremote.protocols.androidtv

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.net.ClientIdentity
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalSocket
import io.github.rakiir.universalremote.core.net.MessageConnection
import io.github.rakiir.universalremote.core.net.PinnedTrust
import io.github.rakiir.universalremote.protocols.common.ConnectedDevice
import io.github.rakiir.universalremote.protocols.common.NotPairedException
import io.github.rakiir.universalremote.protocols.common.REMOTE_NAME
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.common.TvSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

/**
 * Android TV and Google TV: the Android TV Remote protocol, version 2. Protocol
 * Buffers messages over TLS on port 6466; the TV recognises the phone by the
 * certificate it paired with. Payloads are Android key names such as
 * `KEYCODE_HOME`, or their numbers.
 */
class AndroidTvDevice(
    private val endpoint: LocalEndpoint,
    private val credential: TvCredential,
    idleTimeoutMillis: Long = IDLE_TIMEOUT_MILLIS,
) : ConnectedDevice(idleTimeoutMillis) {

    override suspend fun handleOffline(payload: String): CommandResult? {
        AndroidKeys.code(payload)
        return null
    }

    override suspend fun open(): TvSession {
        val identity = credential.secret?.let { runCatching { ClientIdentity.decode(it) }.getOrNull() } ?: throw NotPairedException()
        val connection = connect(endpoint, PinnedTrust(credential.certificatePin, identity))
        return object : TvSession {
            override val isOpen get() = connection.isOpen
            override suspend fun deliver(payload: String) = withContext(Dispatchers.IO) {
                connection.write(ProtoWriter().message(KEY_INJECT) { int(1, AndroidKeys.code(payload)); int(2, DIRECTION_SHORT) }.framed())
            }
            override fun close() = connection.close()
        }
    }

    internal companion object {
        const val DEFAULT_PORT = 6466

        // Fields of RemoteMessage.
        const val CONFIGURE = 1
        const val SET_ACTIVE = 2
        const val PING_REQUEST = 8
        const val PING_RESPONSE = 9
        const val KEY_INJECT = 10
        const val START = 40

        private const val DIRECTION_SHORT = 3
        /** Ping (1), keys (2), power (32) and volume (64). Text input and voice are not used. */
        private const val FEATURES = 1 or 2 or 32 or 64
        private const val READY_TIMEOUT_MILLIS = 5_000L
        private const val START_GRACE_MILLIS = 1_500L

        /** Connects and completes the greeting, after which the TV accepts keys. */
        suspend fun connect(endpoint: LocalEndpoint, trust: PinnedTrust): MessageConnection<ProtoMessage> =
            withContext(Dispatchers.IO) {
                val connection = try {
                    MessageConnection(LocalSocket.open(endpoint, trust), ProtoMessage::read) { message ->
                        message.message(PING_REQUEST)?.let { ping ->
                            write(ProtoWriter().message(PING_RESPONSE) { int(1, ping.int(1) ?: 0) }.framed())
                        } != null
                    }
                } catch (e: IOException) {
                    throw rejectedOr(e)
                }
                try {
                    greet(connection)
                    connection
                } catch (e: Throwable) {
                    connection.close()
                    throw if (e is IOException) rejectedOr(e) else e
                }
            }

        private suspend fun greet(connection: MessageConnection<ProtoMessage>) {
            var features = FEATURES
            var active = false
            while (true) {
                val message = try {
                    connection.receive(if (active) START_GRACE_MILLIS else READY_TIMEOUT_MILLIS)
                } catch (e: SocketTimeoutException) {
                    // Not every version announces that it has started.
                    if (active) return else throw e
                }
                when {
                    message.has(CONFIGURE) -> {
                        message.message(CONFIGURE)?.int(1)?.takeIf { it != 0 }?.let { features = FEATURES and it }
                        connection.write(ProtoWriter().message(CONFIGURE) {
                            int(1, features)
                            message(2) {
                                string(1, REMOTE_NAME)
                                string(2, REMOTE_NAME)
                                int(3, 1)
                                string(4, "1")
                                string(5, "atvremote")
                                string(6, "1.0.0")
                            }
                        }.framed())
                    }
                    message.has(SET_ACTIVE) -> {
                        connection.write(ProtoWriter().message(SET_ACTIVE) { int(1, features) }.framed())
                        active = true
                    }
                    message.has(START) -> return
                }
            }
        }

        /** A TV that does not know the phone's certificate ends the connection during or right after the handshake. */
        private fun rejectedOr(e: IOException): Exception {
            val causes = generateSequence<Throwable>(e) { it.cause }.toList()
            val changed = causes.any { it is java.security.cert.CertificateException }
            val closed = causes.any { it is SSLException || it is EOFException }
            return if (closed && !changed) NotPairedException(NotPairedException.ACCESS_WITHDRAWN) else e
        }
    }
}
