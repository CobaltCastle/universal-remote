package io.github.rakiir.universalremote.protocols.common

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.net.LocalEndpoint

/** What the owner has to do to give this phone access. */
enum class PairingMethod { APPROVE_ON_TV, PIN_FROM_TV, KEY_FROM_TV_SETTINGS }

sealed interface PairingResult {
    /** [endpoint] is the port that worked; [credential] must be stored encrypted. */
    class Paired(val endpoint: LocalEndpoint, val credential: TvCredential) : PairingResult

    /** The TV now shows a code. Call [finish] with it, or [cancel] to take it off the screen. */
    abstract class PinRequired : PairingResult {
        abstract suspend fun finish(pin: String): PairingResult

        /** Best effort. */
        abstract suspend fun cancel()
    }

    data class Failed(val reason: String) : PairingResult
}

/** Runs one pairing step and reports anything that goes wrong as [PairingResult.Failed]. */
internal suspend fun pairing(block: suspend () -> PairingResult): PairingResult {
    var result: PairingResult? = null
    val outcome = safely { result = block(); CommandResult.Success }
    return if (outcome is CommandResult.Failure) PairingResult.Failed(outcome.reason) else result!!
}
