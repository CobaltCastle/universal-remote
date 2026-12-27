package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.models.Device
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakeStore : DeviceStore {
    val all = MutableStateFlow<Map<String, Device>>(emptyMap())
    override fun observeAll(): Flow<List<Device>> = all.map { it.values.toList() }
    override fun observe(id: String): Flow<Device?> = all.map { it[id] }
    override suspend fun get(id: String) = all.value[id]
    override suspend fun save(device: Device) { all.value += device.id to device }
    override suspend fun delete(id: String) { all.value -= id }
}

/** Secrets by connection id. */
class FakeCredentials : DeviceCredentials {
    val secrets = mutableMapOf<String, String>()
    override suspend fun get(connectionId: String) = secrets[connectionId]
    override suspend fun put(connectionId: String, secret: String) { secrets[connectionId] = secret }
    override suspend fun has(connectionId: String) = connectionId in secrets
    override suspend fun remove(connectionId: String) { secrets -= connectionId }
}
