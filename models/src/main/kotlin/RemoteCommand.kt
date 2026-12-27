package io.github.rakiir.universalremote.models

/**
 * One command a device can receive, from the bundled catalog or added by the
 * user. [payload] is only meaningful to the protocol of the connection it is for.
 */
data class RemoteCommand(val id: String, val label: String, val payload: String, val custom: Boolean)

/** One step of an activity. [deviceId] is null when the device was deleted. */
data class CommandStep(val deviceId: String?, val payload: String, val delayMillis: Long = 0)
