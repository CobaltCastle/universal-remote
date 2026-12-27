package io.github.rakiir.universalremote.core.net

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket

/** Opens raw connections for protocols that are not HTTP. Every one is checked against [LocalNetworkPolicy]. */
object LocalSocket {
    /** Blocking; call it on an I/O dispatcher. A TLS endpoint needs [trust], because TVs use self-signed certificates. */
    fun open(
        endpoint: LocalEndpoint,
        trust: PinnedTrust?,
        connectTimeoutMillis: Int = 3_000,
        handshakeTimeoutMillis: Int = 5_000,
    ): Socket {
        LocalNetworkPolicy.requireLocal(endpoint.address)
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(endpoint.address, endpoint.port), connectTimeoutMillis)
            plain.soTimeout = handshakeTimeoutMillis
            plain.tcpNoDelay = true
            if (!endpoint.useTls) return plain
            requireNotNull(trust) { "A TLS connection needs a trust decision" }
            val host = endpoint.address.hostAddress.substringBefore('%')
            return (trust.socketFactory.createSocket(plain, host, endpoint.port, true) as SSLSocket).apply { startHandshake() }
        } catch (e: Throwable) {
            runCatching { plain.close() }
            throw e
        }
    }
}

/**
 * A connection that exchanges framed messages. A reader thread takes messages
 * off the socket, so keep-alives are answered even while nobody is waiting.
 */
class MessageConnection<T : Any>(
    private val socket: Socket,
    private val read: (DataInputStream) -> T,
    /** Handles a message on the reader thread; returns false to pass it on to [receive]. */
    private val handle: MessageConnection<T>.(T) -> Boolean = { false },
) : Closeable {
    private val output = socket.getOutputStream()
    private val incoming = Channel<T>(CAPACITY)
    @Volatile private var failure: IOException? = null
    @Volatile private var closed = false

    val isOpen: Boolean get() = !closed

    init {
        socket.soTimeout = 0
        Thread({
            try {
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                while (!closed) {
                    val message = read(input)
                    // When nobody is listening the oldest messages are the ones to lose.
                    if (!handle(message)) while (incoming.trySend(message).isFailure && !closed) incoming.tryReceive()
                }
            } catch (e: IOException) {
                failure = e
            } finally {
                close()
            }
        }, "local-connection").apply { isDaemon = true }.start()
    }

    /** Blocking; call it on an I/O dispatcher. */
    fun write(bytes: ByteArray) {
        if (closed) throw IOException("Connection closed")
        synchronized(output) {
            output.write(bytes)
            output.flush()
        }
    }

    /** Next message. Throws [SocketTimeoutException] if none arrives in time and [IOException] once closed. */
    suspend fun receive(timeoutMillis: Long): T {
        val result = withTimeoutOrNull(timeoutMillis) { incoming.receiveCatching() }
            ?: throw SocketTimeoutException("No answer from the device")
        return result.getOrNull() ?: throw IOException("Connection closed by the device", failure)
    }

    /** Drops messages that arrived earlier and that nobody asked for. */
    fun discardPending() {
        while (incoming.tryReceive().isSuccess) Unit
    }

    override fun close() {
        closed = true
        incoming.close()
        runCatching { socket.close() }
    }

    private companion object {
        const val CAPACITY = 64
    }
}
