package io.github.rakiir.universalremote.protocols.common

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.Waker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun wakeTv(waker: Waker, credential: TvCredential, endpoint: LocalEndpoint): CommandResult {
    if (credential.macAddresses.isEmpty()) {
        return CommandResult.Failure("The TV did not share its network address when pairing, so it cannot be turned on from here")
    }
    withContext(Dispatchers.IO) {
        credential.macAddresses.forEach { waker.wake(it, endpoint.address) }
    }
    return CommandResult.Success
}
