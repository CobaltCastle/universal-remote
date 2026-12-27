package io.github.rakiir.universalremote.models

/** A device the user added. Everything here is stored on the phone only. */
data class Device(
    val id: String,
    val name: String,
    val categoryId: String,
    val protocolId: String,
    val manufacturerId: String? = null,
    val modelId: String? = null,
    /** IP address or local name, or the Bluetooth address once a Bluetooth device is paired. */
    val host: String? = null,
    val port: Int? = null,
    val useTls: Boolean = false,
    val favorite: Boolean = false,
    /** Locally cached metadata from discovery; never sent anywhere. */
    val discoveredName: String? = null,
    val discoveredModel: String? = null,
    val lastSeenAtEpochMillis: Long? = null,
    val createdAtEpochMillis: Long = System.currentTimeMillis(),
)
