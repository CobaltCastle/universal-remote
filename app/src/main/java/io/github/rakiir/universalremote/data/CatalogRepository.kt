package io.github.rakiir.universalremote.data

import android.content.Context
import android.net.Uri
import io.github.rakiir.universalremote.core.CommandSource
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.SavedConnection
import io.github.rakiir.universalremote.models.catalog.CatalogParser
import io.github.rakiir.universalremote.models.catalog.CommandDefinition
import io.github.rakiir.universalremote.models.catalog.DeviceCatalog
import io.github.rakiir.universalremote.models.catalog.ProtocolDefinition
import io.github.rakiir.universalremote.models.catalog.TelevisionDatabase
import io.github.rakiir.universalremote.protocols.Protocols
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

/**
 * Loads the device catalog into Room on first launch and whenever another
 * version becomes the current one. The catalog comes with the app
 * (assets/catalog/catalog.json), or from a newer file the user imports.
 * Nothing is ever downloaded.
 */
class CatalogRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val preferences: AppPreferences,
) : CommandSource {
    val manufacturers = db.catalog().observeManufacturers()
    val models = db.catalog().observeModels()
    val protocols = db.catalog().observeProtocols()
    val categories = db.catalog().observeCategories()

    private val mutex = Mutex()
    private val current = MutableStateFlow<TelevisionDatabase?>(null)
    private val importedFile get() = File(context.filesDir, "catalog.json")

    /** The catalog in use, with the lookups for televisions. */
    suspend fun televisions(): TelevisionDatabase = current.value ?: mutex.withLock {
        current.value ?: withContext(Dispatchers.IO) { TelevisionDatabase(imported() ?: bundled()) }.also { current.value = it }
    }

    suspend fun catalog(): DeviceCatalog = televisions().catalog

    private fun bundled(): DeviceCatalog =
        CatalogParser.parse(context.assets.open(ASSET_PATH).bufferedReader().use { it.readText() })

    /** The imported catalog, unless the app has caught up with it or no longer understands it. */
    private fun imported(): DeviceCatalog? {
        val file = importedFile.takeIf { it.exists() } ?: return null
        val catalog = runCatching { check(file.readText()) }.getOrNull()
        if (catalog != null && catalog.catalogVersion > bundled().catalogVersion) return catalog
        file.delete()
        return null
    }

    private fun check(text: String): DeviceCatalog {
        val catalog = CatalogParser.parse(text)
        require(catalog.protocols.all { it.id in Protocols.IMPLEMENTED }) { "It uses protocols this version of the app does not have" }
        return catalog
    }

    /** Replaces the catalog with a newer one from a file the user chose. Throws with the reason if it cannot be used. */
    suspend fun import(uri: Uri): Int {
        val text = withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val bytes = input.readBytes()
                require(bytes.size <= MAX_BYTES) { "The file is too large" }
                bytes.decodeToString()
            } ?: error("Could not open the chosen file")
        }
        val catalog = withContext(Dispatchers.IO) {
            try {
                check(text)
            } catch (e: SerializationException) {
                throw IllegalArgumentException("This is not a device catalog this version of the app can read")
            }
        }
        val installed = catalog().catalogVersion
        require(catalog.catalogVersion > installed) { "Version ${catalog.catalogVersion} is not newer than the installed version $installed" }
        mutex.withLock {
            withContext(Dispatchers.IO) { importedFile.writeText(text) }
            current.value = TelevisionDatabase(catalog)
        }
        ensureSeeded()
        return catalog.catalogVersion
    }

    suspend fun protocolDefinitions(): List<ProtocolDefinition> = catalog().protocols

    suspend fun protocol(id: String): ProtocolDefinition? = catalog().protocol(id)

    /** The buttons of a connection: its own command set, or that of the device's type. */
    override suspend fun commands(device: Device, connection: SavedConnection): List<CommandDefinition> {
        val catalog = catalog()
        val setId = connection.commandSetId
            ?: catalog.manufacturers.firstOrNull { it.id == device.manufacturerId }?.models?.firstOrNull { it.id == device.modelId }?.commandSetId
        return setId?.let(catalog::commandSet)?.takeIf { it.protocolId == connection.protocolId }?.commands.orEmpty()
    }

    override suspend fun customCommandProtocol(deviceId: String, payload: String): String? =
        db.devices().commands(deviceId).firstOrNull { it.payload == payload }?.protocolId

    suspend fun ensureSeeded() = withContext(Dispatchers.IO) {
        val catalog = catalog()
        if (preferences.installedCatalogVersion() == catalog.catalogVersion) return@withContext
        replace(catalog)
        preferences.setInstalledCatalogVersion(catalog.catalogVersion)
    }

    private suspend fun replace(catalog: DeviceCatalog) {
        db.catalog().replaceCatalog(
            protocols = catalog.protocols.map {
                CatalogProtocolEntity(it.id, it.name, it.transport.name, it.defaultPort, it.requiresCredentials,
                    it.allowsCustomCommands, it.description)
            },
            categories = catalog.categories.map { CatalogCategoryEntity(it.id, it.name) },
            manufacturers = catalog.manufacturers.map { CatalogManufacturerEntity(it.id, it.name) },
            models = catalog.manufacturers.flatMap { m ->
                m.models.map {
                    CatalogModelEntity(m.id, it.id, it.name, it.categoryId, it.protocolIds.joinToString(","),
                        it.commandSetId, it.capabilities.joinToString(","), it.notes)
                }
            },
            commands = catalog.commandSets.flatMap { set ->
                set.commands.mapIndexed { index, c ->
                    CatalogCommandEntity(set.id, c.id, index, c.label, c.payload, c.group)
                }
            },
        )
    }

    companion object {
        const val ASSET_PATH = "catalog/catalog.json"
        private const val MAX_BYTES = 4 * 1024 * 1024
    }
}
