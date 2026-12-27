package io.github.rakiir.universalremote.models

/**
 * One physical device the user owns. Everything here is stored on the phone only.
 *
 * [id] is a random UUID and the only thing that identifies the device. Its
 * manufacturer, model and address are descriptions: two identical TVs are two
 * devices, and a device stays the same when its address changes.
 *
 * How to reach it is kept apart, in [connections], because a TV can be
 * controlled in several ways (for example over the network and by infrared) and
 * must not become several devices because of that.
 */
data class Device(
    val id: String,
    /** Chosen by the user, and independent of what the device calls itself. */
    val name: String,
    val categoryId: String,
    val manufacturerId: String? = null,
    /** The device type from the catalog, if it was added by type. */
    val modelId: String? = null,
    /** The model family from the television database, if it was identified. */
    val familyId: String? = null,
    /** As printed on the device, for example `QN55Q80AAFXZA`. */
    val modelNumber: String? = null,
    val favorite: Boolean = false,
    val connections: List<SavedConnection> = emptyList(),
    val preferredConnectionId: String? = null,
    /** What is known about the physical device, for recognising it when it is discovered again. */
    val identifiers: Set<DeviceIdentifier> = emptySet(),
    val createdAtEpochMillis: Long = System.currentTimeMillis(),
) {
    /** The connection used for commands. Null for a device that has none at the moment. */
    val preferred: SavedConnection?
        get() = connections.firstOrNull { it.id == preferredConnectionId } ?: connections.firstOrNull()

    fun connection(id: String?): SavedConnection? = connections.firstOrNull { it.id == id }

    /** Adds [connection] or replaces the one with the same id. */
    fun with(connection: SavedConnection, preferred: Boolean = false): Device = copy(
        connections = if (connections.any { it.id == connection.id }) {
            connections.map { if (it.id == connection.id) connection else it }
        } else {
            connections + connection
        },
        preferredConnectionId = if (preferred || this.preferred == null) connection.id else this.preferred?.id,
    )
}

/**
 * One way to control a [Device]. Each has its own settings and, stored
 * separately and encrypted, its own credential.
 */
data class SavedConnection(
    val id: String,
    val protocolId: String,
    /** Local address or host name, or the Bluetooth address. It can change at any time and never identifies a device. */
    val host: String? = null,
    val port: Int? = null,
    val useTls: Boolean = false,
    /** The buttons this connection offers. Null means the ones of the device's catalog type. */
    val commandSetId: String? = null,
    /** Infrared only: the code profile in use. */
    val irProfileId: String? = null,
    /** When the user confirmed that the device reacted to this connection. */
    val confirmedAtEpochMillis: Long? = null,
    /** Where the device describes itself, as `port/path` or `port/path` with an `s:` prefix for HTTPS. */
    val descriptionLocation: String? = null,
    /** What the device called itself when it was found; never sent anywhere. */
    val discoveredName: String? = null,
    val discoveredModel: String? = null,
    val lastSeenAtEpochMillis: Long? = null,
)
