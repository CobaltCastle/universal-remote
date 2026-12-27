package io.github.rakiir.universalremote.protocols

import io.github.rakiir.universalremote.core.net.ClientIdentity
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.X509TrustManager

/** TLS material for a pretend TV: self-signed, like the real ones. */
class FakeTvIdentity {
    val identity: ClientIdentity = ClientIdentity.generate()

    private val context: SSLContext = run {
        val (key, certificate) = identity.encode().split('.').map { Base64.getDecoder().decode(it) }
        val store = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(
                "tv", KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key)), CharArray(0),
                arrayOf(CertificateFactory.getInstance("X.509").generateCertificate(certificate.inputStream())),
            )
        }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }
        val acceptAnyClient = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        SSLContext.getInstance("TLS").apply { init(keys.keyManagers, arrayOf(acceptAnyClient), null) }
    }

    fun serverSocket(port: Int = 0, wantClientCertificate: Boolean = false): ServerSocket =
        (context.serverSocketFactory.createServerSocket(port, 50, InetAddress.getLoopbackAddress()) as SSLServerSocket)
            .apply { wantClientAuth = wantClientCertificate }

    fun context() = context
}

fun plainServerSocket(): ServerSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())

/** Accepts connections and runs [serve] for each on its own thread, until closed. */
class FakeServer(private val server: ServerSocket, private val serve: (Socket) -> Unit) : Closeable {
    val port: Int get() = server.localPort
    val connections = CopyOnWriteArrayList<Socket>()

    init {
        daemon {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                connections += socket
                daemon { runCatching { socket.use(serve) } }
            }
        }
    }

    fun dropConnections() = connections.forEach { it.close() }

    override fun close() {
        server.close()
        dropConnections()
    }

    private fun daemon(block: () -> Unit) = Thread(block).apply { isDaemon = true }.start()
}

/** Server side of a WebSocket, enough to talk to the app's client. */
class FakeWebSocket(private val socket: Socket) {
    private val input = DataInputStream(socket.getInputStream())
    val path: String

    init {
        val lines = generateSequence { readLine() }.takeWhile { it.isNotEmpty() }.toList()
        path = lines.first().split(' ')[1]
        val key = lines.first { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }.substringAfter(':').trim()
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
        )
        raw("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
    }

    private fun readLine() = buildString { while (true) { val c = input.read().toChar(); if (c == '\n') break; if (c != '\r') append(c) } }

    private fun raw(bytes: ByteArray) = socket.getOutputStream().run { write(bytes); flush() }

    fun frame(first: Int, payload: ByteArray) {
        require(payload.size < 126 || payload.size < 0x10000)
        val length = if (payload.size < 126) byteArrayOf(payload.size.toByte())
        else byteArrayOf(126, (payload.size ushr 8).toByte(), payload.size.toByte())
        raw(byteArrayOf(first.toByte()) + length + payload)
    }

    fun send(text: String) = frame(0x81, text.toByteArray())

    /** Next frame as opcode and text. */
    fun receiveFrame(): Pair<Int, String> {
        val opcode = input.readUnsignedByte() and 0x0f
        val second = input.readUnsignedByte()
        check(second and 0x80 != 0) { "Client frames must be masked" }
        val length = when (val short = second and 0x7f) { 126 -> input.readUnsignedShort(); 127 -> input.readLong().toInt(); else -> short }
        val mask = ByteArray(4).also(input::readFully)
        val payload = ByteArray(length).also(input::readFully)
        payload.indices.forEach { payload[it] = (payload[it].toInt() xor mask[it % 4].toInt()).toByte() }
        return opcode to String(payload)
    }

    fun receive(): String = receiveFrame().second
}
