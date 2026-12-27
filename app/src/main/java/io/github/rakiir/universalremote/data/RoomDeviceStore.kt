package io.github.rakiir.universalremote.data

import androidx.room.Embedded
import androidx.room.Relation
import io.github.rakiir.universalremote.core.DeviceStore
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.DeviceIdentifier
import io.github.rakiir.universalremote.models.IdentifierKind
import io.github.rakiir.universalremote.models.SavedConnection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** A device with everything that belongs to it, as the database returns it. */
data class StoredDevice(
    @Embedded val device: DeviceEntity,
    @Relation(parentColumn = "id", entityColumn = "deviceId") val connections: List<DeviceConnectionEntity>,
    @Relation(parentColumn = "id", entityColumn = "deviceId") val identifiers: List<DeviceIdentifierEntity>,
) {
    fun toModel() = Device(
        id = device.id, name = device.name, categoryId = device.categoryId, manufacturerId = device.manufacturerId,
        modelId = device.modelId, familyId = device.familyId, modelNumber = device.modelNumber, favorite = device.favorite,
        connections = connections.sortedBy { it.position }.map {
            SavedConnection(
                id = it.id, protocolId = it.protocolId, host = it.host, port = it.port, useTls = it.useTls, commandSetId = it.commandSetId,
                irProfileId = it.irProfileId, confirmedAtEpochMillis = it.confirmedAtEpochMillis, descriptionLocation = it.descriptionLocation,
                discoveredName = it.discoveredName, discoveredModel = it.discoveredModel, lastSeenAtEpochMillis = it.lastSeenAtEpochMillis,
            )
        },
        preferredConnectionId = device.preferredConnectionId,
        identifiers = identifiers.mapNotNull { stored ->
            IdentifierKind.entries.firstOrNull { it.name == stored.kind }?.let { DeviceIdentifier.of(it, stored.value) }
        }.toSet(),
        createdAtEpochMillis = device.createdAtEpochMillis,
    )
}

/** Keeps devices in the on-device Room database. */
class RoomDeviceStore(private val dao: DeviceDao) : DeviceStore {
    override fun observeAll(): Flow<List<Device>> = dao.observeAll().map { list -> list.map { it.toModel() } }
    override fun observe(id: String): Flow<Device?> = dao.observe(id).map { it?.toModel() }
    override suspend fun get(id: String): Device? = dao.get(id)?.toModel()
    override suspend fun delete(id: String) = dao.delete(id)

    override suspend fun save(device: Device) = dao.save(
        DeviceEntity(
            id = device.id, name = device.name, categoryId = device.categoryId, manufacturerId = device.manufacturerId,
            modelId = device.modelId, familyId = device.familyId, modelNumber = device.modelNumber, favorite = device.favorite,
            preferredConnectionId = device.preferredConnectionId, createdAtEpochMillis = device.createdAtEpochMillis,
        ),
        device.connections.mapIndexed { index, it ->
            DeviceConnectionEntity(
                id = it.id, deviceId = device.id, position = index, protocolId = it.protocolId, host = it.host, port = it.port,
                useTls = it.useTls, commandSetId = it.commandSetId, irProfileId = it.irProfileId,
                confirmedAtEpochMillis = it.confirmedAtEpochMillis, descriptionLocation = it.descriptionLocation,
                discoveredName = it.discoveredName, discoveredModel = it.discoveredModel, lastSeenAtEpochMillis = it.lastSeenAtEpochMillis,
            )
        },
        device.identifiers.map { DeviceIdentifierEntity(device.id, it.kind.name, it.value) },
    )
}
