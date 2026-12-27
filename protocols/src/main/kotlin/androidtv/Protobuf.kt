package io.github.rakiir.universalremote.protocols.androidtv

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException

/** The small part of the Protocol Buffers wire format that the Android TV remote protocol uses. */
internal class ProtoMessage private constructor(private val fields: Map<Int, Any>) {
    fun has(field: Int) = field in fields
    fun int(field: Int): Int? = (fields[field] as? Long)?.toInt()
    fun bytes(field: Int): ByteArray? = fields[field] as? ByteArray

    /** A nested message, or null if the field is missing or malformed. */
    fun message(field: Int): ProtoMessage? = bytes(field)?.let { runCatching { parse(it) }.getOrNull() }

    companion object {
        private const val MAX_BYTES = 256 * 1024

        /** Reads one length-prefixed message. */
        fun read(input: DataInputStream): ProtoMessage {
            val length = varint { input.readUnsignedByte() }
            if (length !in 0..MAX_BYTES) throw IOException("Message too large")
            return parse(ByteArray(length.toInt()).also(input::readFully))
        }

        fun parse(bytes: ByteArray): ProtoMessage {
            var position = 0
            fun next(): Int = if (position < bytes.size) bytes[position++].toInt() and 0xff else throw IOException("Truncated message")
            fun take(count: Long): ByteArray {
                if (count !in 0..(bytes.size - position).toLong()) throw IOException("Truncated message")
                return bytes.copyOfRange(position, position + count.toInt()).also { position += count.toInt() }
            }
            val fields = mutableMapOf<Int, Any>()
            while (position < bytes.size) {
                val tag = varint(::next)
                fields[(tag ushr 3).toInt()] = when ((tag and 7).toInt()) {
                    0 -> varint(::next)
                    1 -> take(8)
                    2 -> take(varint(::next))
                    5 -> take(4)
                    else -> throw IOException("Unknown wire type")
                }
            }
            return ProtoMessage(fields)
        }

        private fun varint(next: () -> Int): Long {
            var value = 0L
            for (shift in 0 until 64 step 7) {
                val byte = next()
                value = value or ((byte and 0x7f).toLong() shl shift)
                if (byte and 0x80 == 0) return value
            }
            throw IOException("Malformed number")
        }
    }
}

internal class ProtoWriter {
    private val output = ByteArrayOutputStream()

    fun int(field: Int, value: Int) = apply { varint(field shl 3); varint(value) }
    fun string(field: Int, value: String) = bytes(field, value.toByteArray())
    fun message(field: Int, build: ProtoWriter.() -> Unit = {}) = bytes(field, ProtoWriter().apply(build).output.toByteArray())

    fun bytes(field: Int, value: ByteArray) = apply {
        varint((field shl 3) or 2)
        varint(value.size)
        output.write(value)
    }

    /** The message with its length in front, as sent on the wire. */
    fun framed(): ByteArray {
        val body = output.toByteArray()
        return ProtoWriter().apply { varint(body.size) }.output.toByteArray() + body
    }

    /** All numbers this protocol sends are non-negative. */
    private fun varint(value: Int) {
        var rest = value
        while (rest > 0x7f) {
            output.write((rest and 0x7f) or 0x80)
            rest = rest ushr 7
        }
        output.write(rest)
    }
}
