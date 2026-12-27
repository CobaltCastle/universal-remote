package io.github.rakiir.universalremote.protocols.infrared

import kotlin.math.abs

/** What the transmitter sends: a carrier that is switched on and off. [pattern] alternates on and off times in microseconds. */
class IrSignal(val carrierHz: Int, val pattern: IntArray) {
    val durationMicros: Int get() = pattern.sum()

    override fun equals(other: Any?) = other is IrSignal && carrierHz == other.carrierHz && pattern.contentEquals(other.pattern)
    override fun hashCode() = 31 * carrierHz + pattern.contentHashCode()
    override fun toString() = "IrSignal($carrierHz Hz, ${pattern.joinToString()})"
}

/** Builds a pattern. Neighbouring marks, and neighbouring spaces, become one. */
internal class PatternWriter {
    private val times = mutableListOf<Int>()

    /** Carrier on. */
    fun mark(micros: Int) = add(micros, on = true)

    /** Carrier off. A signal cannot start with it. */
    fun space(micros: Int) = add(micros, on = false)

    private fun add(micros: Int, on: Boolean) {
        val lastIsOn = times.size % 2 == 1
        when {
            times.isEmpty() && !on -> Unit
            times.isNotEmpty() && lastIsOn == on -> times[times.lastIndex] += micros
            else -> times += micros
        }
    }

    /** Fills up with silence, so that the frame that began at [start] takes [micros] in total. */
    fun padTo(micros: Int, start: Int = 0) = space((micros - (total - start)).coerceAtLeast(MIN_GAP))

    val total: Int get() = times.sum()
    fun build(): IntArray = times.toIntArray()

    private companion object {
        const val MIN_GAP = 8_000
    }
}

/** Reads a pattern that a receiver recorded, which is never exact. */
internal class PatternReader(private val pattern: IntArray, private var index: Int = 0) {
    private var used = 0

    fun hasMore() = index < pattern.size

    /** Whether the next time is roughly [micros]; if so, moves past it. */
    fun accept(micros: Int): Boolean {
        val next = pattern.getOrNull(index) ?: return false
        if (used != 0 || !next.isNear(micros)) return false
        index++
        return true
    }

    /** The end of a frame: a long silence, or nothing more. */
    fun acceptGap(min: Int = 6_000): Boolean {
        if (index >= pattern.size) return true
        if (used != 0 || pattern[index] < min) return false
        index++
        return true
    }

    /** Pulse distance coding: the mark is constant and the space carries the bit. Null if the pattern breaks off. */
    fun distanceBits(count: Int, mark: Int, zero: Int, one: Int): IntArray? = IntArray(count) {
        if (!accept(mark)) return null
        when { accept(zero) -> 0; accept(one) -> 1; else -> return null }
    }

    /** Pulse width coding: the space is constant and the mark carries the bit. The last space may be part of the gap. */
    fun widthBits(count: Int, space: Int, zero: Int, one: Int): IntArray? = IntArray(count) {
        val bit = when { accept(zero) -> 0; accept(one) -> 1; else -> return null }
        if (it < count - 1 && !accept(space)) return null
        bit
    }

    /** Biphase coding: one half of a bit, [unit] long. Returns whether the carrier was on, or null at the end. */
    fun half(unit: Int): Boolean? {
        if (index >= pattern.size) return false.takeIf { index == pattern.size }
        val on = index % 2 == 0
        val units = ((pattern[index] + unit / 2) / unit).coerceAtLeast(1)
        used++
        // The silence after the last bit swallows its second half.
        if (used >= units) { index++; used = 0 }
        return on
    }

    private fun Int.isNear(expected: Int) = abs(this - expected) <= maxOf(expected / 4, 150)
}

internal fun Int.bitsLsbFirst(count: Int) = IntArray(count) { this ushr it and 1 }
internal fun Int.bitsMsbFirst(count: Int) = IntArray(count) { this ushr (count - 1 - it) and 1 }
internal fun IntArray.lsbFirst(from: Int = 0, count: Int = size - from) = (0 until count).sumOf { this[from + it] shl it }
internal fun IntArray.msbFirst(from: Int = 0, count: Int = size - from) = (0 until count).fold(0) { value, i -> value * 2 + this[from + i] }
