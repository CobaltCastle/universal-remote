package io.github.rakiir.universalremote.protocols.infrared

/**
 * One infrared encoding. A command is written as the encoding's name and its
 * hexadecimal fields, for example `nec:04FB:02`; the values are the ones the
 * protocol transmits, so they do not depend on how a list prints them.
 */
interface IrProtocol {
    val name: String
    val carrierHz: Int

    /** Number of hexadecimal digits of each field. */
    val fields: List<IntRange>

    /** [toggle] tells a new press from a held button, in protocols that do. */
    fun encode(values: List<Int>, toggle: Boolean = false): IntArray

    /** The fields of the first frame in [pattern], or null if it is not this protocol. */
    fun decode(pattern: IntArray): List<Int>?

    fun format(values: List<Int>): String =
        values.zip(fields).joinToString(":", "$name:") { (value, digits) -> "%0${digits.first}X".format(value) }

    companion object {
        val ALL: List<IrProtocol> = listOf(Nec, Samsung32, Rc5, Rc6, Sirc(12), Sirc(15), Sirc(20), Sharp, Panasonic, Rca)

        /** Every reading of a recorded signal as a command. Usually one or none. */
        fun decodeAll(pattern: IntArray): List<String> = ALL.mapNotNull { p -> p.decode(pattern)?.let(p::format) }
    }
}

private fun invert(byte: Int) = byte.inv() and 0xFF

private fun PatternWriter.distance(bits: IntArray, mark: Int, zero: Int, one: Int) = bits.forEach {
    mark(mark)
    space(if (it == 1) one else zero)
}

/**
 * NEC and its extended form, 38 kHz. The address is given as the two bytes that
 * are sent. A command of two digits is followed by its inverse; one of four digits is sent as is.
 */
object Nec : IrProtocol {
    override val name = "nec"
    override val carrierHz = 38_000
    override val fields = listOf(4..4, 2..4)

    override fun encode(values: List<Int>, toggle: Boolean): IntArray {
        val (address, command) = values
        val data = if (command > 0xFF) listOf(command shr 8, command and 0xFF) else listOf(command, invert(command))
        return PatternWriter().apply {
            mark(9_000); space(4_500)
            (listOf(address shr 8, address and 0xFF) + data).forEach { distance(it.bitsLsbFirst(8), MARK, ZERO, ONE) }
            mark(MARK); padTo(108_000)
        }.build()
    }

    override fun decode(pattern: IntArray): List<Int>? = PatternReader(pattern).run {
        if (!accept(9_000) || !accept(4_500)) return null
        val bits = distanceBits(32, MARK, ZERO, ONE) ?: return null
        if (!accept(MARK) || !acceptGap()) return null
        val bytes = List(4) { bits.lsbFirst(it * 8, 8) }
        listOf(bytes[0] shl 8 or bytes[1], if (bytes[3] == invert(bytes[2])) bytes[2] else bytes[2] shl 8 or bytes[3])
    }

    private const val MARK = 562
    private const val ZERO = 562
    private const val ONE = 1_687
}

/** Samsung televisions, 38 kHz: like NEC with a shorter leader. */
object Samsung32 : IrProtocol {
    override val name = "samsung"
    override val carrierHz = 38_000
    override val fields = listOf(4..4, 2..2)

    override fun encode(values: List<Int>, toggle: Boolean): IntArray = PatternWriter().apply {
        val (address, command) = values
        mark(4_500); space(4_500)
        listOf(address shr 8, address and 0xFF, command, invert(command)).forEach { distance(it.bitsLsbFirst(8), MARK, ZERO, ONE) }
        mark(MARK); padTo(108_000)
    }.build()

    override fun decode(pattern: IntArray): List<Int>? = PatternReader(pattern).run {
        if (!accept(4_500) || !accept(4_500)) return null
        val bits = distanceBits(32, MARK, ZERO, ONE) ?: return null
        if (!accept(MARK) || !acceptGap()) return null
        val bytes = List(4) { bits.lsbFirst(it * 8, 8) }
        if (bytes[3] != invert(bytes[2])) return null
        listOf(bytes[0] shl 8 or bytes[1], bytes[2])
    }

    private const val MARK = 560
    private const val ZERO = 560
    private const val ONE = 1_690
}

/** Sony SIRC with 12, 15 or 20 bits, 40 kHz. TVs react only after several equal frames. */
class Sirc(private val bits: Int) : IrProtocol {
    private val addressBits = bits - COMMAND_BITS
    override val name = "sony$bits"
    override val carrierHz = 40_000
    override val fields = listOf(if (bits == 20) 4..4 else 2..2, 2..2)

    override fun encode(values: List<Int>, toggle: Boolean): IntArray {
        val (address, command) = values
        require(address < (1 shl addressBits) && command < (1 shl COMMAND_BITS)) { "Out of range for Sony with $bits bits" }
        return PatternWriter().apply {
            repeat(FRAMES) {
                val start = total
                mark(START); space(SPACE)
                (command.bitsLsbFirst(COMMAND_BITS) + address.bitsLsbFirst(addressBits)).forEach {
                    mark(if (it == 1) ONE else ZERO); space(SPACE)
                }
                padTo(45_000, start)
            }
        }.build()
    }

    override fun decode(pattern: IntArray): List<Int>? = PatternReader(pattern).run {
        if (!accept(START) || !accept(SPACE)) return null
        val data = widthBits(bits, SPACE, ZERO, ONE) ?: return null
        if (!acceptGap()) return null
        listOf(data.lsbFirst(COMMAND_BITS), data.lsbFirst(0, COMMAND_BITS))
    }

    private companion object {
        const val COMMAND_BITS = 7
        const val FRAMES = 3
        const val START = 2_400
        const val SPACE = 600
        const val ZERO = 600
        const val ONE = 1_200
    }
}

/** Philips RC-5, 36 kHz, with the extension to 128 commands. */
object Rc5 : IrProtocol {
    override val name = "rc5"
    override val carrierHz = 36_000
    override val fields = listOf(2..2, 2..2)
    private const val HALF = 889

    override fun encode(values: List<Int>, toggle: Boolean): IntArray {
        val (address, command) = values
        require(address < 32 && command < 128) { "Out of range for RC-5" }
        val bits = intArrayOf(1, 1 - (command shr 6), if (toggle) 1 else 0) + address.bitsMsbFirst(5) + (command and 0x3F).bitsMsbFirst(6)
        return PatternWriter().apply {
            // A one is off, then on. The silent first half of the first bit cannot be sent.
            bits.forEach { if (it == 1) { space(HALF); mark(HALF) } else { mark(HALF); space(HALF) } }
            padTo(113_778)
        }.build()
    }

    override fun decode(pattern: IntArray): List<Int>? = PatternReader(pattern).run {
        val bits = IntArray(14) {
            val first = if (it == 0) false else half(HALF) ?: return null
            val second = half(HALF) ?: return null
            if (first == second) return null
            if (second) 1 else 0
        }
        if (bits[0] != 1 || !acceptRest()) return null
        listOf(bits.msbFirst(3, 5), bits.msbFirst(8, 6) + (1 - bits[1]) * 64)
    }

    private fun PatternReader.acceptRest() = half(HALF) == false
}

/** Philips RC-6 mode 0, 36 kHz. */
object Rc6 : IrProtocol {
    override val name = "rc6"
    override val carrierHz = 36_000
    override val fields = listOf(2..2, 2..2)
    private const val UNIT = 444

    override fun encode(values: List<Int>, toggle: Boolean): IntArray = PatternWriter().apply {
        val (address, command) = values
        fun bit(value: Int, width: Int = UNIT) = if (value == 1) { mark(width); space(width) } else { space(width); mark(width) }
        mark(6 * UNIT); space(2 * UNIT)
        bit(1)
        repeat(3) { bit(0) }
        bit(if (toggle) 1 else 0, 2 * UNIT)
        (address.bitsMsbFirst(8) + command.bitsMsbFirst(8)).forEach { bit(it) }
        padTo(107_000)
    }.build()

    override fun decode(pattern: IntArray): List<Int>? = PatternReader(pattern).run {
        if (!accept(6 * UNIT) || !accept(2 * UNIT)) return null
        fun bit(halves: Int = 1): Int? {
            val times = List(halves * 2) { half(UNIT) ?: return null }
            val first = times.take(halves).distinct().singleOrNull() ?: return null
            val second = times.drop(halves).distinct().singleOrNull() ?: return null
            return if (first == second) null else if (first) 1 else 0
        }
        if (bit() != 1) return null
        repeat(3) { if (bit() != 0) return null }
        bit(2) ?: return null
        val bits = IntArray(16) { bit() ?: return null }
        if (half(UNIT) != false) return null
        listOf(bits.msbFirst(0, 8), bits.msbFirst(8, 8))
    }
}

/** Sharp, 38 kHz: every command is sent twice, the second time inverted. The extension bit is added to the address as 0x20. */
object Sharp : IrProtocol {
    override val name = "sharp"
    override val carrierHz = 38_000
    override val fields = listOf(2..2, 2..2)
    private const val MARK = 320
    private const val ZERO = 680
    private const val ONE = 1_680
    private const val GAP = 40_000
    private const val INVERTED = 0x7FE0

    override fun encode(values: List<Int>, toggle: Boolean): IntArray {
        val (address, command) = values
        require(address < 64) { "Out of range for Sharp" }
        val data = (address and 0x1F) or (command shl 5) or (address shr 5 shl 13)
        return PatternWriter().apply {
            for (word in listOf(data, data xor INVERTED)) {
                distance(word.bitsLsbFirst(15), MARK, ZERO, ONE)
                mark(MARK); space(GAP)
            }
        }.build()
    }

    override fun decode(pattern: IntArray): List<Int>? = PatternReader(pattern).run {
        val first = frame() ?: return null
        if (hasMore() && frame() != first xor INVERTED || first and 0x4000 != 0) return null
        listOf((first and 0x1F) or (first shr 13 and 1 shl 5), first shr 5 and 0xFF)
    }

    private fun PatternReader.frame(): Int? = distanceBits(15, MARK, ZERO, ONE)?.takeIf { accept(MARK) && acceptGap() }?.lsbFirst()
}

/** Panasonic's use of the Kaseikyo format, 37 kHz: device, subdevice and function. */
object Panasonic : IrProtocol {
    override val name = "panasonic"
    override val carrierHz = 37_000
    override val fields = listOf(2..2, 2..2, 2..2)
    private const val UNIT = 432
    private val VENDOR = listOf(0x02, 0x20)

    override fun encode(values: List<Int>, toggle: Boolean): IntArray = PatternWriter().apply {
        val (device, subdevice, function) = values
        mark(8 * UNIT); space(4 * UNIT)
        (VENDOR + listOf(device, subdevice, function, device xor subdevice xor function)).forEach { distance(it.bitsLsbFirst(8), UNIT, UNIT, 3 * UNIT) }
        mark(UNIT); padTo(130_000)
    }.build()

    override fun decode(pattern: IntArray): List<Int>? = PatternReader(pattern).run {
        if (!accept(8 * UNIT) || !accept(4 * UNIT)) return null
        val bits = distanceBits(48, UNIT, UNIT, 3 * UNIT) ?: return null
        if (!accept(UNIT) || !acceptGap()) return null
        val bytes = List(6) { bits.lsbFirst(it * 8, 8) }
        if (bytes.take(2) != VENDOR || bytes[2] xor bytes[3] xor bytes[4] != bytes[5]) return null
        bytes.subList(2, 5)
    }
}

/** RCA, 56 kHz, or 38 kHz as TCL uses it: the frame carries every bit a second time, inverted. */
object Rca : IrProtocol {
    override val name = "rca"
    override val carrierHz = 56_000
    override val fields = listOf(1..1, 2..2)
    private const val MARK = 500
    private const val ZERO = 1_000
    private const val ONE = 2_000

    override fun encode(values: List<Int>, toggle: Boolean): IntArray = PatternWriter().apply {
        val (address, command) = values
        val data = address shl 8 or command
        mark(4_000); space(4_000)
        distance(data.bitsMsbFirst(12) + (data xor 0xFFF).bitsMsbFirst(12), MARK, ZERO, ONE)
        mark(MARK); padTo(64_000)
    }.build()

    override fun decode(pattern: IntArray): List<Int>? = PatternReader(pattern).run {
        if (!accept(4_000) || !accept(4_000)) return null
        val bits = distanceBits(24, MARK, ZERO, ONE) ?: return null
        if (!accept(MARK) || !acceptGap()) return null
        if (bits.msbFirst(0, 12) xor bits.msbFirst(12, 12) != 0xFFF) return null
        listOf(bits.msbFirst(0, 4), bits.msbFirst(4, 8))
    }
}
