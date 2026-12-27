package io.github.rakiir.universalremote.infrared

import android.content.Context
import android.hardware.ConsumerIrManager
import io.github.rakiir.universalremote.core.ir.IrBlaster
import io.github.rakiir.universalremote.core.ir.IrException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The infrared transmitter some phones have, through Android's ConsumerIrManager. Other phones report none. */
class PhoneIrBlaster(context: Context) : IrBlaster {
    private val manager: ConsumerIrManager? = context.getSystemService(ConsumerIrManager::class.java)

    override val isAvailable: Boolean by lazy { runCatching { manager?.hasIrEmitter() }.getOrNull() == true }

    override val carrierRanges: List<IntRange> by lazy {
        if (!isAvailable) return@lazy emptyList()
        runCatching { manager?.carrierFrequencies }.getOrNull().orEmpty().map { it.minFrequency..it.maxFrequency }
    }

    /** The system call blocks until the signal has been sent. */
    override suspend fun transmit(carrierHz: Int, pattern: IntArray): Unit = withContext(Dispatchers.IO) {
        val transmitter = manager?.takeIf { isAvailable } ?: throw IrException("This phone has no infrared transmitter")
        try {
            transmitter.transmit(carrierHz, pattern)
        } catch (e: RuntimeException) {
            // Phones differ in what they refuse and in how they say so.
            throw IrException("The phone's infrared transmitter refused the signal")
        }
    }
}
