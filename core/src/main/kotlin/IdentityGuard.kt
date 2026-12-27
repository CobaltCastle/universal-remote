package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.core.discovery.DeviceMatcher
import io.github.rakiir.universalremote.core.discovery.Sameness
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.DeviceIdentifier
import io.github.rakiir.universalremote.models.DeviceIdentity
import io.github.rakiir.universalremote.models.IdentifierKind
import io.github.rakiir.universalremote.models.SavedConnection
import java.util.concurrent.ConcurrentHashMap

/** Asks a device who it is, without sending any credential. Implemented by the protocols module. */
fun interface IdentityProbe {
    /** Null when the device does not answer or does not tell. [descriptionLocation] is where it described itself when it was found. */
    suspend fun identify(protocolId: String, endpoint: LocalEndpoint, descriptionLocation: String?): DeviceIdentity?
}

/**
 * Makes sure that an address still belongs to the device it was saved for,
 * before a command or a credential is sent there. Routers hand out addresses
 * again, and with two identical TVs the wrong one would react without a trace.
 */
class IdentityGuard(private val probe: IdentityProbe, private val now: () -> Long = System::currentTimeMillis) {
    private class Seen(val endpoint: LocalEndpoint, val sameness: Sameness, val until: Long)

    private val seen = ConcurrentHashMap<String, Seen>()

    suspend fun check(device: Device, connection: SavedConnection, endpoint: LocalEndpoint): Sameness {
        if (device.identifiers.none { it.kind.isStable }) return Sameness.UNKNOWN
        seen[connection.id]?.let { if (it.endpoint == endpoint && now() < it.until) return it.sameness }
        val identity = probe.identify(connection.protocolId, endpoint, connection.descriptionLocation)
        val sameness = if (identity == null) Sameness.UNKNOWN else compare(device, identity)
        seen[connection.id] = Seen(endpoint, sameness, now() + if (sameness == Sameness.SAME) REMEMBER_MILLIS else RETRY_MILLIS)
        return sameness
    }

    private fun compare(device: Device, identity: DeviceIdentity): Sameness {
        val sameness = DeviceMatcher.compare(device.identifiers, identity.identifiers)
        // In general one TV can have several UPnP names, but this one was read from the same place as before.
        fun names(ids: Set<DeviceIdentifier>) = ids.filter { it.kind == IdentifierKind.UPNP_UDN }
        val renamed = names(device.identifiers).isNotEmpty() && names(identity.identifiers).isNotEmpty() &&
            names(identity.identifiers).none { it in device.identifiers }
        return if (sameness == Sameness.UNKNOWN && renamed) Sameness.DIFFERENT else sameness
    }

    fun forget(connectionId: String) { seen -= connectionId }

    private companion object {
        const val REMEMBER_MILLIS = 10 * 60_000L
        const val RETRY_MILLIS = 15_000L
    }
}
