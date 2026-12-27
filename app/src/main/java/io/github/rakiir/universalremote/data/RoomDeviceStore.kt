package io.github.rakiir.universalremote.data

import io.github.rakiir.universalremote.core.DeviceStore
import io.github.rakiir.universalremote.models.Device
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Keeps devices in the on-device Room database. */
class RoomDeviceStore(private val dao: DeviceDao) : DeviceStore {
    override fun observeAll(): Flow<List<Device>> = dao.observeAll().map { list -> list.map { it.toModel() } }
    override fun observe(id: String): Flow<Device?> = dao.observe(id).map { it?.toModel() }
    override suspend fun get(id: String): Device? = dao.get(id)?.toModel()
    override suspend fun save(device: Device) = dao.upsert(device.toEntity())
    override suspend fun delete(id: String) = dao.delete(id)
}

private fun DeviceEntity.toModel() = Device(
    id = id, name = name, categoryId = categoryId, protocolId = protocolId, manufacturerId = manufacturerId,
    modelId = modelId, host = host, port = port, useTls = useTls, favorite = favorite, discoveredName = discoveredName,
    discoveredModel = discoveredModel, lastSeenAtEpochMillis = lastSeenAtEpochMillis, createdAtEpochMillis = createdAtEpochMillis,
)

private fun Device.toEntity() = DeviceEntity(
    id = id, name = name, categoryId = categoryId, protocolId = protocolId, manufacturerId = manufacturerId,
    modelId = modelId, host = host, port = port, useTls = useTls, favorite = favorite, discoveredName = discoveredName,
    discoveredModel = discoveredModel, lastSeenAtEpochMillis = lastSeenAtEpochMillis, createdAtEpochMillis = createdAtEpochMillis,
)
