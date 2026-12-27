package io.github.rakiir.universalremote.core.ir

import java.io.IOException

/** The phone cannot send this signal. The message is shown to the user. */
class IrException(message: String) : IOException(message)

/** The phone's infrared transmitter. The app implements it with Android's ConsumerIrManager. */
interface IrBlaster {
    /** Whether the phone has a transmitter at all. Most phones do not. */
    val isAvailable: Boolean

    /** Carrier frequencies in Hz the transmitter can produce. Empty when the phone does not say. */
    val carrierRanges: List<IntRange>

    /** Sends alternating on and off times in microseconds, starting with on. Returns when the signal has been sent. */
    suspend fun transmit(carrierHz: Int, pattern: IntArray)

    fun supports(carrierHz: Int): Boolean = isAvailable && (carrierRanges.isEmpty() || carrierRanges.any { carrierHz in it })

    companion object {
        val UNAVAILABLE = object : IrBlaster {
            override val isAvailable = false
            override val carrierRanges = emptyList<IntRange>()
            override suspend fun transmit(carrierHz: Int, pattern: IntArray) = throw IrException("This phone has no infrared transmitter")
        }
    }
}
