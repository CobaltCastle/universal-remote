package io.github.rakiir.universalremote.models.catalog

import io.github.rakiir.universalremote.models.DeviceCapabilities
import kotlinx.serialization.json.Json

class CatalogValidationException(val problems: List<String>) :
    IllegalArgumentException("Invalid device catalog:\n" + problems.joinToString("\n") { "  - $it" })

object CatalogParser {
    const val SUPPORTED_SCHEMA_VERSION = 2

    private val json = Json { ignoreUnknownKeys = false }

    fun parse(text: String): DeviceCatalog {
        val catalog = json.decodeFromString(DeviceCatalog.serializer(), text)
        validate(catalog)
        return catalog
    }

    fun validate(catalog: DeviceCatalog) {
        val problems = mutableListOf<String>()
        if (catalog.schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            problems += "schemaVersion ${catalog.schemaVersion} is not supported (expected $SUPPORTED_SCHEMA_VERSION)"
        }
        fun duplicates(kind: String, ids: List<String>) {
            ids.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
                .forEach { problems += "duplicate $kind id '$it'" }
        }
        duplicates("protocol", catalog.protocols.map { it.id })
        duplicates("category", catalog.categories.map { it.id })
        duplicates("manufacturer", catalog.manufacturers.map { it.id })
        duplicates("commandSet", catalog.commandSets.map { it.id })

        val protocolIds = catalog.protocols.map { it.id }.toSet()
        val categoryIds = catalog.categories.map { it.id }.toSet()
        val commandSetIds = catalog.commandSets.map { it.id }.toSet()

        catalog.protocols.forEach { p ->
            p.defaultPort?.let { if (it !in 1..65535) problems += "protocol '${p.id}' has invalid port $it" }
        }
        catalog.commandSets.forEach { set ->
            if (set.protocolId !in protocolIds) problems += "commandSet '${set.id}' references unknown protocol '${set.protocolId}'"
            duplicates("command in '${set.id}'", set.commands.map { it.id })
        }
        catalog.manufacturers.forEach { m ->
            duplicates("model in '${m.id}'", m.models.map { it.id })
            m.models.forEach { model ->
                val where = "model '${m.id}/${model.id}'"
                if (model.categoryId !in categoryIds) problems += "$where references unknown category '${model.categoryId}'"
                if (model.protocolIds.isEmpty()) problems += "$where lists no protocols"
                model.protocolIds.filter { it !in protocolIds }
                    .forEach { problems += "$where references unknown protocol '$it'" }
                model.capabilities.filterNot(DeviceCapabilities::isKnown).forEach { problems += "$where has unknown capability '$it'" }
                model.commandSetId?.let { if (it !in commandSetIds) problems += "$where references unknown commandSet '$it'" }
            }
        }
        televisions(catalog, problems)
        if (problems.isNotEmpty()) throw CatalogValidationException(problems)
    }

    private fun televisions(catalog: DeviceCatalog, problems: MutableList<String>) {
        val manufacturers = catalog.manufacturers.map { it.id }.toSet()
        val families = catalog.modelFamilies.associateBy { it.id }
        val commandSets = catalog.commandSets.associateBy { it.id }
        fun duplicates(kind: String, ids: List<String>) =
            ids.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.forEach { problems += "duplicate $kind '$it'" }
        fun manufacturer(where: String, id: String) {
            if (id !in manufacturers) problems += "$where references unknown manufacturer '$id'"
        }
        fun family(where: String, id: String, manufacturerId: String) {
            if (families[id]?.manufacturerId != manufacturerId) problems += "$where references unknown family '$id' of '$manufacturerId'"
        }
        fun commandSet(where: String, id: String, protocolId: String) {
            if (commandSets[id]?.protocolId != protocolId) problems += "$where references '$id', which is no command set for '$protocolId'"
        }

        duplicates("network driver", catalog.networkDrivers.map { it.protocolId })
        duplicates("model family", catalog.modelFamilies.map { it.id })
        duplicates("television model", catalog.televisionModels.map { "${it.manufacturerId}/${ModelNumber.normalize(it.modelNumber)}" })
        duplicates("infrared profile", catalog.irProfiles.map { it.id })
        duplicates("compatibility", catalog.compatibility.map { "${it.manufacturerId}/${it.familyId}/${it.protocolId}" })

        catalog.networkDrivers.forEach { driver ->
            val where = "network driver '${driver.protocolId}'"
            val protocol = catalog.protocol(driver.protocolId)
            if (protocol == null) problems += "$where references an unknown protocol"
            else if (protocol.requiresCredentials != (driver.authentication != Authentication.NONE)) {
                problems += "$where and its protocol disagree on whether pairing is needed"
            }
            if (driver.controlPorts.isEmpty()) problems += "$where has no control port"
            (driver.controlPorts + driver.otherPorts).filter { it.port !in 1..65535 }.forEach { problems += "$where has invalid port ${it.port}" }
        }
        catalog.modelFamilies.forEach { family ->
            val where = "model family '${family.id}'"
            manufacturer(where, family.manufacturerId)
            family.modelPatterns.filter { runCatching { Regex(it) }.isFailure }.forEach { problems += "$where has an invalid pattern '$it'" }
            if (family.yearFrom != null && family.yearTo != null && family.yearFrom > family.yearTo) problems += "$where ends before it starts"
        }
        catalog.televisionModels.forEach { family("television model '${it.modelNumber}'", it.familyId, it.manufacturerId) }
        catalog.compatibility.forEach { entry ->
            val where = "compatibility of '${entry.familyId ?: entry.manufacturerId}'"
            manufacturer(where, entry.manufacturerId)
            entry.familyId?.let { family(where, it, entry.manufacturerId) }
            commandSet(where, entry.commandSetId, entry.protocolId)
        }
        catalog.irProfiles.forEach { profile ->
            val where = "infrared profile '${profile.id}'"
            if (commandSets[profile.commandSetId]?.protocolId?.let(catalog::protocol)?.transport != Transport.INFRARED) {
                problems += "$where references '${profile.commandSetId}', which is no infrared command set"
            }
            if (profile.carrierHz !in 20_000..60_000) problems += "$where has an implausible carrier frequency"
            if (profile.appliesTo.isEmpty()) problems += "$where is for no television"
            profile.appliesTo.forEach { target ->
                manufacturer(where, target.manufacturerId)
                target.familyIds.forEach { family(where, it, target.manufacturerId) }
            }
        }
    }
}
