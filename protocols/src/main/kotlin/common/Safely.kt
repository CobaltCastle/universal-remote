package io.github.rakiir.universalremote.protocols.common

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.ConnectionResult
import io.github.rakiir.universalremote.core.net.ChangedCertificateException
import io.github.rakiir.universalremote.core.net.NonLocalDestinationException

/**
 * Runs a check of a connection. A TV that answers but no longer accepts the phone
 * needs pairing; anything else that goes wrong is reported as [safely] does.
 */
internal suspend fun connecting(block: suspend () -> Unit): ConnectionResult {
    var unpaired: NotPairedException? = null
    val outcome = safely {
        try { block() } catch (e: NotPairedException) { unpaired = e; throw e }
        CommandResult.Success
    }
    return when {
        unpaired != null -> ConnectionResult.NeedsPairing(unpaired?.message.orEmpty())
        outcome is CommandResult.Failure -> ConnectionResult.Failed(outcome.reason)
        else -> ConnectionResult.Connected
    }
}

/** Turns everything that can go wrong while talking to a device into a message the user can act on. */
internal suspend fun safely(block: suspend () -> CommandResult): CommandResult = try {
    block()
} catch (e: NonLocalDestinationException) {
    CommandResult.Failure("Blocked: destination is not on the local network")
} catch (e: java.net.SocketTimeoutException) {
    CommandResult.Failure("The device did not respond in time")
} catch (e: java.io.IOException) {
    CommandResult.Failure(
        if (generateSequence<Throwable>(e) { it.cause }.any { it is ChangedCertificateException }) {
            "This is not the TV you paired with, or it was reset. If you trust it, open it and choose Pair."
        } else {
            "Could not reach the device"
        },
    )
} catch (e: NotPairedException) {
    CommandResult.Failure(e.message.orEmpty())
} catch (e: TvRefusedException) {
    CommandResult.Failure(e.message.orEmpty())
} catch (e: IllegalArgumentException) {
    CommandResult.Failure(e.message ?: "Invalid command")
}
