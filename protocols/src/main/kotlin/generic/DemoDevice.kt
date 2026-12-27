package io.github.rakiir.universalremote.protocols.generic

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.ConnectionResult
import io.github.rakiir.universalremote.core.RemoteDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * An in-app mock device. It performs no I/O at all, which makes it useful for
 * trying the app, for tests, and for checking that the UI works offline.
 */
class DemoDevice : RemoteDevice {
    private val _received = MutableStateFlow<List<String>>(emptyList())
    val received: StateFlow<List<String>> = _received.asStateFlow()

    override suspend fun send(payload: String): CommandResult {
        _received.value = (_received.value + payload).takeLast(50)
        return CommandResult.Success
    }

    override suspend fun connect(): ConnectionResult = ConnectionResult.Connected
}
