package io.github.rakiir.universalremote.protocols.bluetooth

/** A key from the public USB HID usage tables: an ordinary keyboard key or a "consumer" (media) key. */
sealed interface HidKey {
    val usage: Int
    fun press(): HidReport
    fun release(): HidReport

    data class Keyboard(override val usage: Int) : HidKey {
        override fun press() = report(usage)
        override fun release() = report(0)
        private fun report(key: Int) =
            HidReport(HidDescriptor.KEYBOARD_REPORT, ByteArray(HidDescriptor.KEYBOARD_BYTES).also { it[2] = key.toByte() })
    }

    data class Consumer(override val usage: Int) : HidKey {
        override fun press() = report(usage)
        override fun release() = report(0)
        private fun report(key: Int) =
            HidReport(HidDescriptor.CONSUMER_REPORT, byteArrayOf(key.toByte(), (key shr 8).toByte()))
    }

    companion object {
        /** Accepts a name such as `VOLUME_UP`, or a raw usage as `consumer:0x00E9` or `key:0x28`. */
        fun parse(payload: String): HidKey {
            val text = payload.trim()
            NAMED[text.uppercase()]?.let { return it }
            val usage = text.substringAfter(':', "").removePrefix("0x").toIntOrNull(16)
            val key = when (text.substringBefore(':').lowercase()) {
                "key" -> usage?.takeIf { it in 1..HidDescriptor.MAX_KEYBOARD_USAGE }?.let(::Keyboard)
                "consumer" -> usage?.takeIf { it in 1..HidDescriptor.MAX_CONSUMER_USAGE }?.let(::Consumer)
                else -> null
            }
            return requireNotNull(key) { "Unknown Bluetooth key. Use a name such as VOLUME_UP, or a code such as consumer:0xE9" }
        }

        private val NAMED: Map<String, HidKey> = mapOf(
            "UP" to Keyboard(0x52),
            "DOWN" to Keyboard(0x51),
            "LEFT" to Keyboard(0x50),
            "RIGHT" to Keyboard(0x4F),
            "ENTER" to Keyboard(0x28),
            "ESCAPE" to Keyboard(0x29),
            "BACKSPACE" to Keyboard(0x2A),
            "SPACE" to Keyboard(0x2C),
            "POWER" to Consumer(0x30),
            "SLEEP" to Consumer(0x32),
            "MENU" to Consumer(0x40),
            "INFO" to Consumer(0x60),
            "GUIDE" to Consumer(0x8D),
            "CHANNEL_UP" to Consumer(0x9C),
            "CHANNEL_DOWN" to Consumer(0x9D),
            "PLAY" to Consumer(0xB0),
            "PAUSE" to Consumer(0xB1),
            "FAST_FORWARD" to Consumer(0xB3),
            "REWIND" to Consumer(0xB4),
            "NEXT" to Consumer(0xB5),
            "PREVIOUS" to Consumer(0xB6),
            "STOP" to Consumer(0xB7),
            "PLAY_PAUSE" to Consumer(0xCD),
            "MUTE" to Consumer(0xE2),
            "VOLUME_UP" to Consumer(0xE9),
            "VOLUME_DOWN" to Consumer(0xEA),
            "SEARCH" to Consumer(0x221),
            "HOME" to Consumer(0x223),
            "BACK" to Consumer(0x224),
        ) + (1..9).associate { "$it" to Keyboard(0x1D + it) } + ("0" to Keyboard(0x27))
    }
}
