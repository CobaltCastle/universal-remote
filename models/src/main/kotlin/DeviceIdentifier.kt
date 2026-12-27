package io.github.rakiir.universalremote.models

/** Kinds of identifying attributes that protocols expose. */
enum class IdentifierKind(
    /** Whether an equal value means that it is the same physical device. */
    val isStable: Boolean,
    /** Whether a different value means that it is another physical device. */
    val isExclusive: Boolean,
) {
    /** An id the maker gave this one unit, such as Samsung's DUID or Roku's device id. */
    MANUFACTURER_ID(isStable = true, isExclusive = true),
    SERIAL_NUMBER(isStable = true, isExclusive = true),
    /** Unique device name from UPnP. One TV can announce several, so a different one proves nothing. */
    UPNP_UDN(isStable = true, isExclusive = false),
    /** A TV has one for Wi-Fi, one for Ethernet and one for Bluetooth, so a different one proves nothing. */
    MAC(isStable = true, isExclusive = false),
    /** Changes whenever the user renames the device or the router decides so. */
    HOSTNAME(isStable = false, isExclusive = false),
}

/** One identifying attribute of a physical device. Create it with [of], which normalises and filters values. */
@ConsistentCopyVisibility
data class DeviceIdentifier private constructor(val kind: IdentifierKind, val value: String) {
    companion object {
        private val MAC = Regex("^([0-9a-f]{2}[:-]?){5}[0-9a-f]{2}$")
        private val PLACEHOLDER = Regex("^(uuid:)?[0\\-:.]*$|^(unknown|null|none|n/a|serialnumber|12345678|1234567890?)$")

        /** Null when [value] is empty or a placeholder that many devices share. */
        fun of(kind: IdentifierKind, value: String?): DeviceIdentifier? {
            val text = value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it.length <= 128 } ?: return null
            if (PLACEHOLDER.matches(text)) return null
            if (kind != IdentifierKind.MAC) return DeviceIdentifier(kind, text)
            if (!MAC.matches(text)) return null
            val hex = text.filter { it != ':' && it != '-' }
            // Broadcast, multicast and Android's stand-in for "not telling you" are not addresses of a device.
            if (hex.substring(0, 2).toInt(16) and 1 == 1 || hex == "020000000000") return null
            return DeviceIdentifier(kind, hex.chunked(2).joinToString(":"))
        }
    }
}
