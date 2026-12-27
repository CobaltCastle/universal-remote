package io.github.rakiir.universalremote.protocols.vidaa

import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalSocket
import io.github.rakiir.universalremote.core.net.MessageConnection
import io.github.rakiir.universalremote.core.net.PinnedTrust
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.SocketTimeoutException

internal class MqttRefusedException : IOException("The TV refused the login")

/** The part of MQTT 3.1.1 needed to talk to the broker inside a TV: log in, subscribe and publish at QoS 0. */
internal class Mqtt private constructor(private val connection: MessageConnection<Packet>) : Closeable {
    class Packet(val type: Int, val body: ByteArray)
    class Message(val topic: String, val payload: String)

    val isOpen get() = connection.isOpen

    suspend fun subscribe(vararg topics: String) {
        write(SUBSCRIBE, flags = 2) { writeShort(1); topics.forEach { writeUTF(it); writeByte(0) } }
        await(SUBACK)
    }

    suspend fun publish(topic: String, payload: String) = write(PUBLISH) { writeUTF(topic); write(payload.toByteArray()) }

    fun discardPending() = connection.discardPending()

    /** Next message whose topic satisfies [wanted]; others are dropped. */
    suspend fun receive(timeoutMillis: Long, wanted: (String) -> Boolean): Message {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000
        while (true) {
            val remaining = (deadline - System.nanoTime()) / 1_000_000
            if (remaining <= 0) throw SocketTimeoutException("No answer from the TV")
            val packet = connection.receive(remaining)
            if (packet.type != PUBLISH) continue
            val input = DataInputStream(packet.body.inputStream())
            val topic = runCatching { input.readUTF() }.getOrNull() ?: continue
            if (wanted(topic)) return Message(topic, String(input.readBytes()))
        }
    }

    private suspend fun await(type: Int): Packet {
        while (true) connection.receive(REPLY_TIMEOUT_MILLIS).let { if (it.type == type) return it }
    }

    private suspend fun write(type: Int, flags: Int = 0, build: DataOutputStream.() -> Unit) = withContext(Dispatchers.IO) {
        val body = ByteArrayOutputStream().also { DataOutputStream(it).build() }.toByteArray()
        val packet = ByteArrayOutputStream(body.size + 5)
        packet.write((type shl 4) or flags)
        var length = body.size
        do {
            val more = length > 0x7f
            packet.write((length and 0x7f) or (if (more) 0x80 else 0))
            length = length ushr 7
        } while (more)
        packet.write(body)
        connection.write(packet.toByteArray())
    }

    override fun close() = connection.close()

    companion object {
        private const val CONNECT = 1
        private const val CONNACK = 2
        private const val PUBLISH = 3
        private const val SUBSCRIBE = 8
        private const val SUBACK = 9
        private const val CLEAN_SESSION_WITH_LOGIN = 0xc2
        private const val KEEP_ALIVE_SECONDS = 120
        private const val REPLY_TIMEOUT_MILLIS = 5_000L
        private const val MAX_BYTES = 1024 * 1024

        suspend fun connect(endpoint: LocalEndpoint, trust: PinnedTrust, clientId: String, user: String, password: String): Mqtt {
            val socket = withContext(Dispatchers.IO) { LocalSocket.open(endpoint, trust) }
            val mqtt = Mqtt(MessageConnection(socket, ::readPacket))
            try {
                mqtt.write(CONNECT) {
                    writeUTF("MQTT")
                    writeByte(4)
                    writeByte(CLEAN_SESSION_WITH_LOGIN)
                    writeShort(KEEP_ALIVE_SECONDS)
                    writeUTF(clientId)
                    writeUTF(user)
                    writeUTF(password)
                }
                if (mqtt.await(CONNACK).body.getOrNull(1) != 0.toByte()) throw MqttRefusedException()
                return mqtt
            } catch (e: Throwable) {
                mqtt.close()
                throw e
            }
        }

        private fun readPacket(input: DataInputStream): Packet {
            val header = input.readUnsignedByte()
            var length = 0
            for (shift in 0..21 step 7) {
                val byte = input.readUnsignedByte()
                length = length or ((byte and 0x7f) shl shift)
                if (byte and 0x80 == 0) {
                    if (length > MAX_BYTES) throw IOException("Message too large")
                    return Packet(header ushr 4, ByteArray(length).also(input::readFully))
                }
            }
            throw IOException("Malformed packet")
        }
    }
}
