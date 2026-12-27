package io.github.rakiir.universalremote.models.catalog

/** Model numbers are printed and typed with different dashes, spaces and case. */
object ModelNumber {
    private const val MAX_LENGTH = 40

    fun normalize(text: String): String = text.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }.take(MAX_LENGTH)
}

/** How precisely a television was identified. */
enum class MatchLevel { MODEL, FAMILY, MANUFACTURER }

/** The television the user says they have. */
data class TvSelection(
    val manufacturer: ManufacturerDefinition,
    /** As typed or picked. Null when the user does not know it. */
    val modelNumber: String? = null,
    val family: ModelFamilyDefinition? = null,
    val level: MatchLevel = if (family == null) MatchLevel.MANUFACTURER else MatchLevel.FAMILY,
)

/** Something to pick in the model list: a known model number or a whole family. */
data class ModelChoice(val family: ModelFamilyDefinition, val modelNumber: String? = null)

/** A protocol a television may speak, with everything needed to try it. */
data class CompatibleProtocol(
    val protocol: ProtocolDefinition,
    val driver: NetworkDriverDefinition?,
    val commands: CommandSetDefinition,
    val support: Support,
    val notes: String?,
)

data class CompatibleIrProfile(
    val profile: IrProfileDefinition,
    val commands: CommandSetDefinition,
    val verification: IrVerification,
)

/** Answers questions about televisions from the catalog. No network, no Android, no knowledge of any brand. */
class TelevisionDatabase(val catalog: DeviceCatalog) {
    private val patterns = catalog.modelFamilies.associate { family ->
        family.id to family.modelPatterns.map { Regex(it, RegexOption.IGNORE_CASE) }
    }
    private val televisionMakers = (
        catalog.compatibility.map { it.manufacturerId } + catalog.irProfiles.flatMap { p -> p.appliesTo.map { it.manufacturerId } }
        ).toSet()

    /** Makers of televisions whose name contains [query]; those that start with it come first. */
    fun manufacturers(query: String = ""): List<ManufacturerDefinition> {
        val text = query.trim()
        return catalog.manufacturers
            .filter { it.id in televisionMakers && it.name.contains(text, ignoreCase = true) }
            .sortedWith(compareBy({ !it.name.startsWith(text, ignoreCase = true) }, { it.name.lowercase() }))
    }

    fun manufacturer(id: String): ManufacturerDefinition? = catalog.manufacturers.firstOrNull { it.id == id }

    /** The maker with this name, as devices on the network spell it ("Samsung Electronics", "LG Electronics."). */
    fun manufacturerNamed(name: String): ManufacturerDefinition? {
        val words = words(name)
        return catalog.manufacturers.filter { it.id in televisionMakers }
            .filter { maker -> words(maker.name).let { it.isNotEmpty() && words.take(it.size) == it } }
            .maxByOrNull { it.name.length }
    }

    private fun words(name: String) = name.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    /** Families and model numbers of a maker. [query] can be part of a model number, a family name or a year. */
    fun models(manufacturerId: String, query: String = ""): List<ModelChoice> {
        val families = catalog.modelFamilies.filter { it.manufacturerId == manufacturerId }
        val text = query.trim()
        if (text.isEmpty()) return families.map { ModelChoice(it) }
        val number = ModelNumber.normalize(text)
        val known = catalog.televisionModels
            .filter { it.manufacturerId == manufacturerId && number.isNotEmpty() && number in ModelNumber.normalize(it.modelNumber) }
            .mapNotNull { model -> families.firstOrNull { it.id == model.familyId }?.let { ModelChoice(it, model.modelNumber) } }
        val year = text.toIntOrNull()?.takeIf { it in 1990..2100 }
        val matching = families.filter { family ->
            family.name.contains(text, ignoreCase = true) || family.platform.contains(text, ignoreCase = true) ||
                matches(family, number) || (year != null && (family.yearFrom ?: 0) <= year && year <= (family.yearTo ?: 9999))
        }
        return known + matching.map { ModelChoice(it) }
    }

    /**
     * Works out what is known about a model number: exactly, by the pattern of
     * its family, or else only by its maker. An unknown number is not an error.
     */
    fun identify(manufacturerId: String, modelNumber: String?): TvSelection? {
        val maker = manufacturer(manufacturerId) ?: return null
        val typed = modelNumber?.trim()?.takeIf { it.isNotEmpty() } ?: return TvSelection(maker)
        val number = ModelNumber.normalize(typed)
        fun family(id: String) = catalog.modelFamilies.first { it.id == id }
        catalog.televisionModels.firstOrNull { it.manufacturerId == manufacturerId && ModelNumber.normalize(it.modelNumber) == number }
            ?.let { return TvSelection(maker, typed, family(it.familyId), MatchLevel.MODEL) }
        val families = catalog.modelFamilies.filter { it.manufacturerId == manufacturerId && matches(it, number) }
        // Patterns that overlap would make this a guess.
        return TvSelection(maker, typed, families.singleOrNull())
    }

    private fun matches(family: ModelFamilyDefinition, number: String): Boolean =
        number.isNotEmpty() && patterns.getValue(family.id).any { it.matchesAt(number, 0) }

    /** Every protocol known for the television, the most promising first. */
    fun protocols(selection: TvSelection): List<CompatibleProtocol> {
        val maker = catalog.compatibility.filter { it.manufacturerId == selection.manufacturer.id }
        val forFamily = selection.family?.let { f -> maker.filter { it.familyId == f.id } }.orEmpty()
        val entries = if (selection.family != null) forFamily else {
            // The family is unknown: whatever any television of this maker speaks is possible.
            val general = maker.filter { it.familyId == null }
            general + maker.filter { it.familyId != null }.map { it.copy(support = Support.POSSIBLE, notes = null) }
        }
        return entries.distinctBy { it.protocolId }.mapNotNull { entry ->
            CompatibleProtocol(
                protocol = catalog.protocol(entry.protocolId) ?: return@mapNotNull null,
                driver = catalog.networkDriver(entry.protocolId),
                commands = catalog.commandSet(entry.commandSetId) ?: return@mapNotNull null,
                support = entry.support,
                notes = entry.notes,
            )
        }.sortedBy { it.support }
    }

    /** Infrared profiles worth trying, the best first: made for this family, then for the maker, then by how well they are verified. */
    fun irProfiles(selection: TvSelection): List<CompatibleIrProfile> = catalog.irProfiles.mapNotNull { profile ->
        val targets = profile.appliesTo.filter { it.manufacturerId == selection.manufacturer.id }
        val target = targets.firstOrNull { selection.family?.id in it.familyIds }
            ?: targets.firstOrNull { it.familyIds.isEmpty() }
            ?: targets.firstOrNull { selection.family == null }
            ?: return@mapNotNull null
        val exact = selection.family?.id in target.familyIds
        catalog.commandSet(profile.commandSetId)?.let { (exact to target.verification) to CompatibleIrProfile(profile, it, target.verification) }
    }.sortedWith(compareBy({ !it.first.first }, { it.first.second })).map { it.second }

    /** Every infrared profile, for choosing one by hand. */
    fun allIrProfiles(): List<CompatibleIrProfile> = catalog.irProfiles.mapNotNull { profile ->
        catalog.commandSet(profile.commandSetId)?.let { CompatibleIrProfile(profile, it, profile.appliesTo.maxOf { t -> t.verification }) }
    }.sortedBy { it.profile.name }
}
