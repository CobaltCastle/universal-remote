package io.github.rakiir.universalremote.models.catalog

import kotlinx.serialization.Serializable

/**
 * The bundled device and protocol metadata shipped inside the APK.
 *
 * Device definitions (this file and `catalog.json`) are deliberately kept
 * separate from protocol implementation code (the `protocols` module): adding a
 * manufacturer or model is a data change, adding a protocol is a code change.
 * Nothing in the catalog is ever downloaded. New entries arrive with app releases
 * or from a newer catalog file the user imports; [catalogVersion] tells which is newer.
 *
 * The television entities refer to each other by id only:
 * a manufacturer has [modelFamilies] and [televisionModels], [compatibility] links
 * them to protocols, [networkDrivers] says how a protocol is reached, and
 * [irProfiles] link them to infrared command sets.
 */
@Serializable
data class DeviceCatalog(
    val schemaVersion: Int,
    val catalogVersion: Int,
    val protocols: List<ProtocolDefinition>,
    val categories: List<CategoryDefinition>,
    val manufacturers: List<ManufacturerDefinition>,
    val commandSets: List<CommandSetDefinition>,
    val networkDrivers: List<NetworkDriverDefinition> = emptyList(),
    val modelFamilies: List<ModelFamilyDefinition> = emptyList(),
    val televisionModels: List<TelevisionModelDefinition> = emptyList(),
    val compatibility: List<CompatibilityDefinition> = emptyList(),
    val irProfiles: List<IrProfileDefinition> = emptyList(),
) {
    fun protocol(id: String): ProtocolDefinition? = protocols.firstOrNull { it.id == id }
    fun commandSet(id: String): CommandSetDefinition? = commandSets.firstOrNull { it.id == id }
    fun networkDriver(protocolId: String): NetworkDriverDefinition? = networkDrivers.firstOrNull { it.protocolId == protocolId }
    fun irProfile(id: String): IrProfileDefinition? = irProfiles.firstOrNull { it.id == id }
}

@Serializable
enum class Transport { HTTP, HTTPS, WEBSOCKET, TCP, UDP, BLUETOOTH, INFRARED, MOCK }

@Serializable
enum class DiscoveryMethod { MDNS, SSDP }

@Serializable
data class DiscoveryHint(
    val method: DiscoveryMethod,
    /** SSDP search target (`ST`) or DNS-SD service type, e.g. `roku:ecp` or `_http._tcp`. */
    val value: String,
    /** SSDP only: ignore answers whose UPnP manufacturer does not start with this. For search targets many brands answer. */
    val manufacturer: String? = null,
)

@Serializable
data class ProtocolDefinition(
    val id: String,
    val name: String,
    val transport: Transport,
    val defaultPort: Int? = null,
    val discovery: List<DiscoveryHint> = emptyList(),
    /** Whether the device must be paired before it accepts commands. */
    val requiresCredentials: Boolean = false,
    /** Whether the device reports its state back, so the app can tell that a command arrived. */
    val stateFeedback: Boolean = false,
    /** Whether the device can be switched off (and on, while it is still reachable). */
    val powerControl: Boolean = false,
    /** Whether a device in standby can be woken. It may still have to be allowed in the TV's settings. */
    val wakeFromSleep: Boolean = false,
    /** Whether the user may add their own commands for this protocol. */
    val allowsCustomCommands: Boolean = false,
    val description: String,
)

@Serializable
data class CategoryDefinition(val id: String, val name: String)

@Serializable
data class ManufacturerDefinition(
    val id: String,
    val name: String,
    val models: List<ModelDefinition> = emptyList(),
)

@Serializable
data class ModelDefinition(
    val id: String,
    val name: String,
    val categoryId: String,
    val protocolIds: List<String>,
    val commandSetId: String? = null,
    val capabilities: List<String> = emptyList(),
    val notes: String? = null,
)

@Serializable
data class CommandSetDefinition(
    val id: String,
    val protocolId: String,
    val commands: List<CommandDefinition>,
)

@Serializable
data class CommandDefinition(
    val id: String,
    val label: String,
    /** Protocol-specific payload, e.g. a Roku ECP key name or `POST /path` for generic HTTP. */
    val payload: String,
    val group: String? = null,
)

@Serializable
enum class Authentication { NONE, APPROVE_ON_TV, PIN_FROM_TV, KEY_FROM_TV_SETTINGS }

@Serializable
data class PortDefinition(val port: Int, val tls: Boolean = false, val purpose: String)

/** How the app reaches a protocol over the network. */
@Serializable
data class NetworkDriverDefinition(
    val protocolId: String,
    /** The first is the usual one. A device is reachable if any of them answers. */
    val controlPorts: List<PortDefinition>,
    /** Further ports the protocol needs, for example for pairing. */
    val otherPorts: List<PortDefinition> = emptyList(),
    val authentication: Authentication = Authentication.NONE,
    /** What the owner has to do, shown before pairing. */
    val instructions: String? = null,
)

/** Televisions of one maker that share a platform. */
@Serializable
data class ModelFamilyDefinition(
    val id: String,
    val manufacturerId: String,
    val name: String,
    val platform: String,
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    /** Regular expressions for the model number, matched from its start and ignoring case, spaces and dashes. */
    val modelPatterns: List<String> = emptyList(),
)

/** One model number that is known exactly. */
@Serializable
data class TelevisionModelDefinition(val modelNumber: String, val manufacturerId: String, val familyId: String)

@Serializable
enum class Support(val label: String) {
    /** Documented or reported for this family. */
    KNOWN("Known to work"),
    /** Expected from the platform. */
    LIKELY("Likely"),
    /** Only some of these televisions have it. */
    POSSIBLE("Possible"),
}

/**
 * Says that televisions can speak a protocol. Without a [familyId] it applies
 * to every television of the maker whose family is unknown.
 */
@Serializable
data class CompatibilityDefinition(
    val manufacturerId: String,
    val familyId: String? = null,
    val protocolId: String,
    val commandSetId: String,
    val support: Support,
    val notes: String? = null,
)

@Serializable
enum class IrVerification(val label: String) {
    /** Published by the maker. */
    DOCUMENTED("Published by the maker"),
    /** Read from real remotes by other projects. */
    COMMUNITY("Reported by others"),
    /** Plausible, but nobody has confirmed it. */
    UNVERIFIED("Not verified"),
}

/** A set of infrared codes. The codes themselves are the command set [commandSetId]. */
@Serializable
data class IrProfileDefinition(
    val id: String,
    val name: String,
    /** The encoding, for display; every command also states it. */
    val encoding: String,
    val carrierHz: Int,
    val commandSetId: String,
    val appliesTo: List<IrTargetDefinition>,
    /** Where the codes come from. */
    val source: String,
)

/** Televisions an infrared profile is for. Without [familyIds] it covers everything from the maker. */
@Serializable
data class IrTargetDefinition(
    val manufacturerId: String,
    val familyIds: List<String> = emptyList(),
    val compatibleModels: List<String> = emptyList(),
    val verification: IrVerification,
)
