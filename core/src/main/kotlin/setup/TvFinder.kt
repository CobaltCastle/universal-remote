package io.github.rakiir.universalremote.core.setup

import io.github.rakiir.universalremote.core.IdentityProbe
import io.github.rakiir.universalremote.core.discovery.DeviceMatcher
import io.github.rakiir.universalremote.core.discovery.FoundDevice
import io.github.rakiir.universalremote.core.discovery.KnownDevice
import io.github.rakiir.universalremote.core.net.EndpointCheck
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalNetworkPolicy
import io.github.rakiir.universalremote.core.net.NonLocalDestinationException
import io.github.rakiir.universalremote.core.net.PortState
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.DiscoveredDevice
import io.github.rakiir.universalremote.models.catalog.CompatibleProtocol
import io.github.rakiir.universalremote.models.catalog.MatchLevel
import io.github.rakiir.universalremote.models.catalog.ModelNumber
import io.github.rakiir.universalremote.models.catalog.ProtocolDefinition
import io.github.rakiir.universalremote.models.catalog.TelevisionDatabase
import io.github.rakiir.universalremote.models.catalog.TvSelection
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.UnknownHostException

/** How well a device on the network fits the TV the user described. It is a hint for the user, who picks the right one. */
enum class Fit(val label: String) {
    MODEL("Same model"),
    MANUFACTURER("Same manufacturer"),
    COMPATIBLE("Could be this TV"),
    OTHER_MODEL("Another model"),
    OTHER("Another device"),
}

data class FoundTv(
    val device: FoundDevice,
    val fit: Fit,
    val known: KnownDevice,
    /** What the described TV can speak and this device answers to. */
    val protocols: List<CompatibleProtocol>,
)

data class SearchProgress(
    val tvs: List<FoundTv> = emptyList(),
    val running: Boolean = false,
    val finished: Boolean = false,
    /** Set when the phone could not search at all, for example without permission to use the local network. */
    val problem: String? = null,
)

/** The state of a search. [problem] is set when the phone could not search at all. */
data class NetworkDevices(val found: List<FoundDevice>, val running: Boolean, val problem: String?)

sealed interface AddressResult {
    data class Found(val tv: FoundTv) : AddressResult
    data class Nothing(val reason: String) : AddressResult
}

/** Searches the local network. The app uses [io.github.rakiir.universalremote.core.DeviceDiscovery]. */
fun interface NetworkSearch {
    fun search(protocols: List<ProtocolDefinition>, onProblem: (IOException) -> Unit): Flow<DiscoveredDevice>
}

/** Finds televisions on the local network and compares them with what the user said and has already set up. */
class TvFinder(
    private val network: NetworkSearch,
    private val identity: IdentityProbe,
    private val endpoints: EndpointCheck = EndpointCheck(),
) {
    /** Everything that answers on the network, as devices that say as much about themselves as they will. */
    fun devices(database: TelevisionDatabase): Flow<NetworkDevices> = channelFlow {
        val answers = linkedMapOf<Pair<String, Any?>, DiscoveredDevice>()
        val mutex = Mutex()
        var problem: String? = null
        suspend fun publish(running: Boolean) = send(NetworkDevices(DeviceMatcher.group(answers.values.toList()), running, problem))
        publish(running = true)
        coroutineScope {
            network.search(database.catalog.protocols.filter { it.discovery.isNotEmpty() }) { problem = BLOCKED }.collect { answer ->
                val key = answer.key to answer.method
                val isNew = mutex.withLock {
                    (key !in answers).also { if (it) { answers[key] = answer; publish(running = true) } }
                }
                // Asking the device itself gives a serial number, which announcements often lack.
                if (isNew) launch {
                    val identified = identify(database, answer) ?: return@launch
                    mutex.withLock { answers[key] = identified; publish(running = true) }
                }
            }
        }
        publish(running = false)
    }

    fun find(database: TelevisionDatabase, selection: TvSelection, saved: List<Device>): Flow<SearchProgress> = devices(database).map {
        SearchProgress(evaluate(database, selection, saved, it.found), it.running, !it.running, it.problem)
    }

    /** Checks one address the user typed, on the few ports the described TV could use. */
    suspend fun at(host: String, database: TelevisionDatabase, selection: TvSelection, saved: List<Device>): AddressResult {
        val address = try {
            LocalNetworkPolicy.requireLocal(host)
        } catch (_: NonLocalDestinationException) {
            return AddressResult.Nothing("Only local addresses are allowed (for example 192.168.1.20 or tv.local)")
        } catch (_: UnknownHostException) {
            return AddressResult.Nothing("There is no device called $host on your local network")
        }
        val candidates = database.protocols(selection).filter { it.driver != null }
        if (candidates.isEmpty()) return AddressResult.Nothing("No network control is known for this TV")
        val states = endpoints.check(address, candidates.flatMap { it.driver!!.controlPorts }.map { it.port }.distinct())
        val services = candidates.mapNotNull { candidate ->
            val port = candidate.driver!!.controlPorts.firstOrNull { states[it.port] == PortState.OPEN } ?: return@mapNotNull null
            val service = DiscoveredDevice(
                key = "${candidate.protocol.id}@${address.hostAddress}", method = null, protocolId = candidate.protocol.id,
                address = address, port = port.port, name = address.hostAddress.orEmpty(),
            )
            identify(database, service) ?: service
        }
        if (services.isEmpty()) {
            return AddressResult.Nothing(
                if (PortState.CLOSED in states.values) "A device answers at $host, but it offers nothing this TV would. Check the address in the TV's network settings."
                else "Nothing answers at $host. Check that the TV is on and that the phone is on the same network.",
            )
        }
        return AddressResult.Found(evaluate(database, selection, saved, DeviceMatcher.group(services)).single())
    }

    private suspend fun identify(database: TelevisionDatabase, service: DiscoveredDevice): DiscoveredDevice? {
        val tls = database.catalog.networkDriver(service.protocolId)?.controlPorts?.firstOrNull { it.port == service.port }?.tls ?: false
        val told = identity.identify(service.protocolId, LocalEndpoint(service.address, service.port, tls), service.descriptionLocation) ?: return null
        return service.copy(
            identifiers = service.identifiers + told.identifiers,
            name = service.name.takeIf { it != service.address.hostAddress } ?: told.name ?: service.name,
            manufacturer = told.manufacturer ?: service.manufacturer,
            model = told.model ?: service.model,
        )
    }

    private fun evaluate(database: TelevisionDatabase, selection: TvSelection, saved: List<Device>, found: List<FoundDevice>): List<FoundTv> {
        val compatible = database.protocols(selection)
        return found.map { device ->
            val protocols = compatible.filter { device.service(it.protocol.id) != null }
            FoundTv(device, fit(database, selection, device, protocols.isNotEmpty()), DeviceMatcher.match(device, saved, found), protocols)
        }.sortedWith(compareBy({ it.fit }, { it.device.name.lowercase() }, { it.device.key }))
    }

    private fun fit(database: TelevisionDatabase, selection: TvSelection, device: FoundDevice, compatible: Boolean): Fit {
        val maker = device.manufacturer?.let(database::manufacturerNamed)
        val fallback = if (compatible) Fit.COMPATIBLE else Fit.OTHER
        // The maker of the platform is often named instead of the TV's: a TCL Roku TV says "Roku".
        if (maker?.id != selection.manufacturer.id) return fallback
        val announced = device.model ?: return Fit.MANUFACTURER
        val wanted = selection.modelNumber?.let(ModelNumber::normalize)
        val number = ModelNumber.normalize(announced)
        if (wanted != null && minOf(wanted.length, number.length) >= SHORTEST_MODEL && (wanted in number || number in wanted)) return Fit.MODEL
        val identified = database.identify(maker.id, announced)
        val other = when {
            identified?.family == null -> false
            selection.family != null && identified.family != selection.family -> true
            else -> selection.level == MatchLevel.MODEL && identified.level == MatchLevel.MODEL
        }
        return if (other) Fit.OTHER_MODEL else Fit.MANUFACTURER
    }

    private companion object {
        const val SHORTEST_MODEL = 5
        const val BLOCKED = "The phone could not search the network. Check that Wi-Fi is on and that no VPN, guest network or " +
            "app setting keeps this app from the local network."
    }
}
