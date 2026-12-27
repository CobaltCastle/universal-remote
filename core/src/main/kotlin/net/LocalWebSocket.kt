package io.github.rakiir.universalremote.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.Inet6Address
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Minimal RFC 6455 WebSocket client for devices on the local network: text
 * messages only, no extensions. Like [LocalHttpClient] it is built on platform
 * sockets, never follows redirects, checks [LocalNetworkPolicy] and never logs
 * message contents.
 */
class LocalWebSocket private constructor(socket: Socket) : Closeable {
    private val message = ByteArrayOutputStream()
    private var messageIsText = false
    private val connection = MessageConnection(socket, ::readFrame) { frame ->
        // Everything except a finished text message is dealt with here.
        when (frame.opcode) {
            OP_PING -> true.also { write(encode(OP_PONG, frame.payload)) }
            OP_CLOSE -> {
                runCatching { write(encode(OP_CLOSE, frame.payload.copyOf(minOf(frame.payload.size, 2)))) }
                throw EOFException("Closed by the device")
            }
            else -> frame.opcode != OP_TEXT
        }
    }

    val isOpen: Boolean get() = connection.isOpen

    suspend fun send(text: String) = withContext(Dispatchers.IO) { connection.write(encode(OP_TEXT, text.toByteArray())) }

    /** See [MessageConnection.receive]. */
    suspend fun receive(timeoutMillis: Long): String = String(connection.receive(timeoutMillis).payload)

    fun discardPending() = connection.discardPending()

    override fun close() = connection.close()

    private class Frame(val opcode: Int, val payload: ByteArray)

    /** Reads up to the next control frame or the end of the next, possibly fragmented, message. */
    private fun readFrame(input: DataInputStream): Frame {
        while (true) {
            val first = input.readUnsignedByte()
            val second = input.readUnsignedByte()
            if (second and 0x80 != 0) throw IOException("Server frames must not be masked")
            val length = when (second) {
                126 -> input.readUnsignedShort().toLong()
                127 -> input.readLong()
                else -> second.toLong()
            }
            if (length < 0 || length + message.size() > MAX_MESSAGE_BYTES) throw IOException("Message too large")
            val payload = ByteArray(length.toInt()).also(input::readFully)
            val opcode = first and 0x0f
            if (opcode >= OP_CLOSE) return Frame(opcode, payload)
            if (opcode != OP_CONTINUATION) {
                message.reset()
                messageIsText = opcode == OP_TEXT
            }
            message.write(payload)
            if (first and FIN != 0) {
                val complete = message.toByteArray()
                message.reset()
                return Frame(if (messageIsText) OP_TEXT else OP_BINARY, complete)
            }
        }
    }

    companion object {
        private const val FIN = 0x80
        private const val OP_CONTINUATION = 0x0
        private const val OP_TEXT = 0x1
        private const val OP_BINARY = 0x2
        private const val OP_CLOSE = 0x8
        private const val OP_PING = 0x9
        private const val OP_PONG = 0xA
        private const val MAX_MESSAGE_BYTES = 1024 * 1024
        private const val MAX_HANDSHAKE_BYTES = 16 * 1024
        private const val ACCEPT_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private val RANDOM = SecureRandom()

        suspend fun connect(endpoint: LocalEndpoint, path: String, trust: PinnedTrust?): LocalWebSocket =
            withContext(Dispatchers.IO) {
                require(path.startsWith("/") && path.none { it <= ' ' }) { "Path must be a local path" }
                val socket = LocalSocket.open(endpoint, trust)
                try {
                    val host = endpoint.address.hostAddress.substringBefore('%')
                    val authority = if (endpoint.address is Inet6Address) "[$host]" else host
                    upgrade(socket, "$authority:${endpoint.port}", path)
                    LocalWebSocket(socket)
                } catch (e: Throwable) {
                    runCatching { socket.close() }
                    throw e
                }
            }

        private fun upgrade(socket: Socket, authority: String, path: String) {
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also(RANDOM::nextBytes))
            val request = "GET $path HTTP/1.1\r\nHost: $authority\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n"
            socket.getOutputStream().apply { write(request.toByteArray()); flush() }

            // Unbuffered on purpose: bytes after the header already belong to the first message.
            val input = socket.getInputStream()
            val response = StringBuilder()
            while (!response.endsWith("\r\n\r\n")) {
                if (response.length > MAX_HANDSHAKE_BYTES) throw IOException("Handshake too large")
                val byte = input.read()
                if (byte < 0) throw EOFException("Closed during the handshake")
                response.append(byte.toChar())
            }
            val lines = response.lines()
            if (lines.first().split(' ').getOrNull(1) != "101") throw IOException("The device refused the connection")
            val accept = lines.firstOrNull { it.startsWith("Sec-WebSocket-Accept:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()
            val expected = Base64.getEncoder()
                .encodeToString(MessageDigest.getInstance("SHA-1").digest((key + ACCEPT_GUID).toByteArray()))
            if (accept != expected) throw IOException("Invalid WebSocket handshake")
        }

        private fun encode(opcode: Int, payload: ByteArray): ByteArray {
            val mask = ByteArray(4).also(RANDOM::nextBytes)
            val frame = ByteArrayOutputStream(payload.size + 14)
            frame.write(FIN or opcode)
            when {
                payload.size < 126 -> frame.write(0x80 or payload.size)
                payload.size <= 0xffff -> {
                    frame.write(0x80 or 126)
                    frame.write(payload.size ushr 8)
                    frame.write(payload.size)
                }
                else -> {
                    frame.write(0x80 or 127)
                    for (shift in 56 downTo 0 step 8) frame.write((payload.size.toLong() ushr shift).toInt())
                }
            }
            frame.write(mask)
            payload.forEachIndexed { i, b -> frame.write(b.toInt() xor mask[i % 4].toInt()) }
            return frame.toByteArray()
        }
    }
}
