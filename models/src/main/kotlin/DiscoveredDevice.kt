package io.github.rakiir.universalremote.models

import io.github.rakiir.universalremote.models.catalog.DiscoveryMethod
import java.net.InetAddress

/** One answer from the local network. It is never sent anywhere; it is only shown to the user. */
data class DiscoveredDevice(
    /** Tells answers of one search apart. Not an identity: it contains the address. */
    val key: String,
    /** Null when the user typed the address. */
    val method: DiscoveryMethod?,
    val protocolId: String,
    val address: InetAddress,
    val port: Int,
    val name: String,
    val manufacturer: String? = null,
    val model: String? = null,
    val identifiers: Set<DeviceIdentifier> = emptySet(),
    val descriptionLocation: String? = null,
)

/** What a device says about itself when asked directly. */
data class DeviceIdentity(
    val identifiers: Set<DeviceIdentifier> = emptySet(),
    val name: String? = null,
    val manufacturer: String? = null,
    val model: String? = null,
)
