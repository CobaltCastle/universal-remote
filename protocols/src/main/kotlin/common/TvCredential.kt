package io.github.rakiir.universalremote.protocols.common

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The TV has not granted this phone access, or has withdrawn it. */
class NotPairedException(message: String = NOT_PAIRED) : Exception(message) {
    companion object {
        const val NOT_PAIRED = "This TV is not paired yet. Open it and choose Pair."
        const val ACCESS_WITHDRAWN = "The TV no longer accepts this phone. Open it and choose Pair."
    }
}

/** The TV answered, but refused the command. */
class TvRefusedException(message: String) : Exception(message)

/**
 * What pairing with a TV produced. It is stored as the device's credential, so
 * it is encrypted at rest and only leaves the phone in a password-protected backup.
 */
@Serializable
data class TvCredential(
    /** Token, client key or pre-shared key. Null for TVs that remember the phone themselves. */
    val secret: String? = null,
    /** Hash of the TV's public key, see `PinnedTrust`. Null when the TV has no encrypted port. */
    val certificatePin: String? = null,
    /** Network adapters to wake when the TV is in standby. */
    val macAddresses: List<String> = emptyList(),
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    override fun toString() = "TvCredential(redacted)"

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(text: String?): TvCredential {
            if (text == null) throw NotPairedException()
            return runCatching { json.decodeFromString(serializer(), text) }.getOrElse { throw NotPairedException() }
        }
    }
}

/** Payload shared by all TV protocols: wakes the TV with whatever mechanism the brand supports. */
internal const val POWER_ON = "power:on"
internal const val POWER_OFF = "power:off"
/** For TVs without a power key of their own: turns the TV off if it is on, and on if it is off. */
internal const val POWER_TOGGLE = "power:toggle"

internal const val REMOTE_NAME = "Universal Remote"
