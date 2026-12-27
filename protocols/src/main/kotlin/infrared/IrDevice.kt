package io.github.rakiir.universalremote.protocols.infrared

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.ConnectionResult
import io.github.rakiir.universalremote.core.RemoteDevice
import io.github.rakiir.universalremote.core.ir.IrBlaster
import io.github.rakiir.universalremote.core.ir.IrException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * An infrared command as text: an encoding with its fields, or `raw:` with a
 * carrier frequency and a recorded pattern, as in `raw:38000:9000,4500,560,…`.
 * `@` and a frequency at the end replaces the usual carrier of the encoding.
 */
object IrPayload {
    private const val MAX_TIMES = 1_024
    /** Android refuses to transmit for longer than two seconds. */
    private const val MAX_MICROS = 2_000_000
    private val CARRIERS = 20_000..60_000

    fun parse(payload: String, toggle: Boolean = false): IrSignal {
        val text = payload.trim()
        val name = text.substringBefore(':').lowercase()
        if (name == "raw") return raw(text.substringAfter(':', ""))
        val protocol = requireNotNull(IrProtocol.ALL.firstOrNull { it.name == name }) { FORMAT }
        val values = text.substringAfter(':').substringBefore('@').split(':')
        require(values.size == protocol.fields.size && values.zip(protocol.fields).all { (value, digits) -> value.length in digits }) { FORMAT }
        val numbers = values.map { requireNotNull(it.toIntOrNull(16)?.takeIf { n -> n >= 0 }) { FORMAT } }
        val carrier = if ('@' in text) carrier(text.substringAfter('@')) else protocol.carrierHz
        return IrSignal(carrier, protocol.encode(numbers, toggle))
    }

    private fun raw(text: String): IrSignal {
        val times = text.substringAfter(':', "").split(',').map { requireNotNull(it.trim().toIntOrNull()) { FORMAT } }
        require(times.size in 2..MAX_TIMES && times.all { it in 1..MAX_MICROS } && times.sumOf { it.toLong() } <= MAX_MICROS) {
            "An infrared pattern needs 2 to $MAX_TIMES times and may take at most two seconds"
        }
        return IrSignal(carrier(text.substringBefore(':')), times.toIntArray())
    }

    private fun carrier(text: String): Int =
        requireNotNull(text.toIntOrNull()?.takeIf { it in CARRIERS }) { "The carrier frequency must be between 20000 and 60000 Hz" }

    private const val FORMAT = "Command must look like 'nec:04FB:02' or 'raw:38000:9000,4500,560'"
}

/**
 * Any device with an infrared receiver. The phone only transmits: it never
 * learns whether a TV received the signal, or how many did.
 */
class IrDevice(private val blaster: IrBlaster) : RemoteDevice {
    private val mutex = Mutex()
    private var toggle = false

    override suspend fun send(payload: String): CommandResult = try {
        val signal = mutex.withLock {
            // TVs take two equal signals for one long press, so every press flips this bit.
            toggle = !toggle
            IrPayload.parse(payload, toggle)
        }
        if (!blaster.isAvailable) throw IrException("This phone has no infrared transmitter")
        if (!blaster.supports(signal.carrierHz)) throw IrException("This phone's transmitter does not support ${signal.carrierHz / 1000} kHz")
        mutex.withLock { blaster.transmit(signal.carrierHz, signal.pattern) }
        CommandResult.Success
    } catch (e: IrException) {
        CommandResult.Failure(e.message.orEmpty())
    } catch (e: IllegalArgumentException) {
        CommandResult.Failure(e.message ?: "Invalid command")
    }

    override suspend fun connect(): ConnectionResult =
        if (blaster.isAvailable) ConnectionResult.Unverified else ConnectionResult.Failed("This phone has no infrared transmitter")
}
