package io.github.rakiir.universalremote.models

/** What a kind of device can do, as declared in the bundled catalog. */
enum class DeviceCapability(val id: String, val label: String) {
    POWER("power", "Power"),
    NAVIGATION("navigation", "Navigation"),
    PLAYBACK("playback", "Playback"),
    VOLUME("volume", "Volume"),
    CHANNELS("channels", "Channels"),
    INPUTS("inputs", "Inputs"),
    TEXT_INPUT("text-input", "Text input"),
    CUSTOM_COMMANDS("custom-commands", "Your own commands"),
}

data class DeviceCapabilities(val capabilities: Set<DeviceCapability>) {
    /** For display, for example "Power, Navigation, Volume". */
    val summary: String get() = capabilities.joinToString { it.label }

    companion object {
        fun isKnown(id: String): Boolean = DeviceCapability.entries.any { it.id == id }

        /** Ids this version does not know are ignored; the catalog parser rejects them before release. */
        fun of(ids: Collection<String>) = DeviceCapabilities(ids.mapNotNull { id -> DeviceCapability.entries.firstOrNull { it.id == id } }.toSet())
    }
}
