package io.github.rakiir.universalremote.protocols.androidtv

/** Key codes from Android's public `KeyEvent` API. Any other code can be sent as a number. */
internal object AndroidKeys {
    private val CODES = mapOf(
        "HOME" to 3, "BACK" to 4,
        "0" to 7, "1" to 8, "2" to 9, "3" to 10, "4" to 11, "5" to 12, "6" to 13, "7" to 14, "8" to 15, "9" to 16,
        "DPAD_UP" to 19, "DPAD_DOWN" to 20, "DPAD_LEFT" to 21, "DPAD_RIGHT" to 22, "DPAD_CENTER" to 23,
        "VOLUME_UP" to 24, "VOLUME_DOWN" to 25, "POWER" to 26, "ENTER" to 66, "DEL" to 67, "MENU" to 82, "SEARCH" to 84,
        "MEDIA_PLAY_PAUSE" to 85, "MEDIA_STOP" to 86, "MEDIA_NEXT" to 87, "MEDIA_PREVIOUS" to 88,
        "MEDIA_REWIND" to 89, "MEDIA_FAST_FORWARD" to 90, "MEDIA_PLAY" to 126, "MEDIA_PAUSE" to 127,
        "VOLUME_MUTE" to 164, "INFO" to 165, "CHANNEL_UP" to 166, "CHANNEL_DOWN" to 167, "TV" to 170, "GUIDE" to 172,
        "CAPTIONS" to 175, "SETTINGS" to 176, "TV_INPUT" to 178,
        "PROG_RED" to 183, "PROG_GREEN" to 184, "PROG_YELLOW" to 185, "PROG_BLUE" to 186, "ASSIST" to 219,
        "SLEEP" to 223, "WAKEUP" to 224,
        "TV_INPUT_HDMI_1" to 243, "TV_INPUT_HDMI_2" to 244, "TV_INPUT_HDMI_3" to 245, "TV_INPUT_HDMI_4" to 246,
    )

    fun code(payload: String): Int =
        CODES[payload.removePrefix("KEYCODE_")].takeIf { payload.startsWith("KEYCODE_") }
            ?: payload.toIntOrNull()?.takeIf { it in 1..999 }
            ?: throw IllegalArgumentException("Unknown Android key '$payload'")
}
