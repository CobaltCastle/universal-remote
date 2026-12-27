package io.github.rakiir.universalremote.models

/** What a kind of device can do, as declared in the bundled catalog. */
enum class DeviceCapability(val id: String, val label: String, /** Command group in the catalog. */ val group: String? = null) {
    POWER("power", "Power", "power"),
    NAVIGATION("navigation", "Navigation", "navigation"),
    PLAYBACK("playback", "Playback", "playback"),
    VOLUME("volume", "Volume", "volume"),
    CHANNELS("channels", "Channels", "channel"),
    INPUTS("inputs", "Inputs", "input"),
    TEXT_INPUT("text-input", "Text input"),
    CUSTOM_COMMANDS("custom-commands", "Your own commands"),
}

data class DeviceCapabilities(
    val capabilities: Set<DeviceCapability>,
    /**
     * The payloads the device itself says it accepts. Null when it does not
     * tell, which is the usual case; then the catalog's commands are offered.
     */
    val supportedPayloads: Set<String>? = null,
) {
    /** For display, for example "Power, Navigation, Volume". */
    val summary: String get() = capabilities.joinToString { it.label }

    companion object {
        val UNKNOWN = DeviceCapabilities(emptySet())

        fun isKnown(id: String): Boolean = DeviceCapability.entries.any { it.id == id }

        /** Ids this version does not know are ignored; the catalog parser rejects them before release. */
        fun of(ids: Collection<String>) = DeviceCapabilities(ids.mapNotNull { id -> DeviceCapability.entries.firstOrNull { it.id == id } }.toSet())

        /** What a list of commands amounts to, judged by the groups they belong to. */
        fun ofGroups(groups: Collection<String?>) =
            DeviceCapabilities(DeviceCapability.entries.filter { it.group != null && it.group in groups }.toSet())
    }
}
