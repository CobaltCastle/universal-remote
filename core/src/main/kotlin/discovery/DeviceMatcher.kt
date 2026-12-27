package io.github.rakiir.universalremote.core.discovery

import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.DeviceIdentifier
import io.github.rakiir.universalremote.models.DiscoveredDevice
import java.net.InetAddress

/** One device on the network with everything it answered in a search. It can speak several protocols. */
data class FoundDevice(val address: InetAddress, val services: List<DiscoveredDevice>) {
    val key: String get() = address.hostAddress.orEmpty()
    val identifiers: Set<DeviceIdentifier> = services.flatMap { it.identifiers }.toSet()
    val manufacturer: String? = services.firstNotNullOfOrNull { it.manufacturer }
    val model: String? = services.firstNotNullOfOrNull { it.model }
    val name: String =
        services.map { it.name }.firstOrNull { it.isNotBlank() && it != key } ?: model ?: key

    fun service(protocolId: String): DiscoveredDevice? = services.firstOrNull { it.protocolId == protocolId }
}

/** Whether two sets of identifying attributes belong to the same physical device. */
enum class Sameness { SAME, DIFFERENT, UNKNOWN }

/** Whether a device on the network is one the user already set up. */
sealed interface KnownDevice {
    data object None : KnownDevice
    /** Proven by an identifier that only one device has. */
    data class Confirmed(val deviceId: String) : KnownDevice
    /** It could be any of these. Only the user can tell. */
    data class Possible(val deviceIds: List<String>) : KnownDevice
}

/**
 * Decides which physical device is which. Manufacturer, model, name and address
 * never prove anything here: identical TVs share the first three, and routers
 * hand out addresses again.
 */
object DeviceMatcher {
    /**
     * Groups the answers of a search by the device that gave them. Repeated
     * announcements collapse; answers from different addresses never do, even if
     * everything else about them is equal.
     */
    fun group(answers: Collection<DiscoveredDevice>): List<FoundDevice> =
        answers.groupBy { it.address }.map { (address, all) ->
            FoundDevice(address, all.groupBy { it.protocolId }.map { (_, same) -> same.reduce(::merge) })
        }

    /** Two announcements of the same service; mDNS and SSDP tell different things about it. */
    private fun merge(a: DiscoveredDevice, b: DiscoveredDevice) = a.copy(
        manufacturer = a.manufacturer ?: b.manufacturer,
        model = a.model ?: b.model,
        name = a.name.takeIf { it != a.address.hostAddress } ?: b.name,
        identifiers = a.identifiers + b.identifiers,
        descriptionLocation = a.descriptionLocation ?: b.descriptionLocation,
    )

    fun compare(a: Set<DeviceIdentifier>, b: Set<DeviceIdentifier>): Sameness {
        val conflict = a.filter { it.kind.isExclusive }.groupBy { it.kind }.any { (kind, values) ->
            val others = b.filter { it.kind == kind }
            others.isNotEmpty() && others.none { it in values }
        }
        return when {
            conflict -> Sameness.DIFFERENT
            a.any { it.kind.isStable && it in b } -> Sameness.SAME
            else -> Sameness.UNKNOWN
        }
    }

    /** [all] is everything the search found, because an identifier that two devices claim proves nothing. */
    fun match(found: FoundDevice, saved: List<Device>, all: List<FoundDevice> = listOf(found)): KnownDevice {
        val same = saved.filter { compare(it.identifiers, found.identifiers) == Sameness.SAME }
        same.singleOrNull()?.let { device ->
            if (all.none { it.address != found.address && compare(device.identifiers, it.identifiers) == Sameness.SAME }) {
                return KnownDevice.Confirmed(device.id)
            }
        }
        val possible = same.ifEmpty {
            saved.filter { compare(it.identifiers, found.identifiers) == Sameness.UNKNOWN && resembles(it, found) }
        }
        return if (possible.isEmpty()) KnownDevice.None else KnownDevice.Possible(possible.map { it.id })
    }

    private fun resembles(device: Device, found: FoundDevice): Boolean =
        device.identifiers.any { !it.kind.isStable && it in found.identifiers } ||
            device.connections.any { connection ->
                val service = found.service(connection.protocolId)
                connection.host == found.key ||
                    (service != null && connection.discoveredName != null &&
                        connection.discoveredName == service.name && connection.discoveredModel == service.model)
            }
}
