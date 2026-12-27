package io.github.rakiir.universalremote.protocols.bluetooth

/** One input report of the remote described by [HidDescriptor]. */
class HidReport(val id: Int, val data: ByteArray)

/**
 * Describes this phone to the TV as a standard keyboard with media keys, the
 * same kind of accessory as an ordinary Bluetooth remote. Defined by the USB HID
 * specification, which Bluetooth reuses.
 */
object HidDescriptor {
    const val KEYBOARD_REPORT = 1
    const val CONSUMER_REPORT = 2

    /** Modifier byte, reserved byte and six keys: the layout every host knows. */
    const val KEYBOARD_BYTES = 8
    const val CONSUMER_BYTES = 2

    const val MAX_KEYBOARD_USAGE = 0x65
    const val MAX_CONSUMER_USAGE = 0x29C

    val BYTES: ByteArray = bytes(
        0x05, 0x01, // Usage Page (Generic Desktop)
        0x09, 0x06, // Usage (Keyboard)
        0xA1, 0x01, // Collection (Application)
        0x85, KEYBOARD_REPORT,
        0x05, 0x07, //   Usage Page (Keyboard)
        0x19, 0xE0, 0x29, 0xE7, //   Modifier keys
        0x15, 0x00, 0x25, 0x01,
        0x75, 0x01, 0x95, 0x08,
        0x81, 0x02, //   Input: 8 one-bit modifiers
        0x75, 0x08, 0x95, 0x01,
        0x81, 0x01, //   Input: reserved byte
        0x05, 0x08, //   Usage Page (LEDs)
        0x19, 0x01, 0x29, 0x05,
        0x75, 0x01, 0x95, 0x05,
        0x91, 0x02, //   Output: 5 LEDs (hosts expect them; they are ignored)
        0x75, 0x03, 0x95, 0x01,
        0x91, 0x01, //   Output: padding
        0x05, 0x07, //   Usage Page (Keyboard)
        0x19, 0x00, 0x29, MAX_KEYBOARD_USAGE,
        0x15, 0x00, 0x25, MAX_KEYBOARD_USAGE,
        0x75, 0x08, 0x95, 0x06,
        0x81, 0x00, //   Input: 6 pressed keys
        0xC0, // End Collection
        0x05, 0x0C, // Usage Page (Consumer)
        0x09, 0x01, // Usage (Consumer Control)
        0xA1, 0x01, // Collection (Application)
        0x85, CONSUMER_REPORT,
        0x19, 0x00, 0x2A, 0x9C, 0x02,
        0x15, 0x00, 0x26, 0x9C, 0x02,
        0x75, 0x10, 0x95, 0x01,
        0x81, 0x00, //   Input: 1 pressed media key
        0xC0, // End Collection
    )

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
}
