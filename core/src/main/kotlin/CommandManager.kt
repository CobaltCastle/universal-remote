package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalNetworkPolicy
import io.github.rakiir.universalremote.core.net.NonLocalDestinationException
import io.github.rakiir.universalremote.models.CommandStep
import io.github.rakiir.universalremote.models.Device
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Turns a stored device plus a command payload into a direct local-network request. */
class CommandManager(
    private val devices: DeviceStore,
    private val credentials: DeviceCredentials,
    private val factory: RemoteDeviceFactory,
    private val log: (String) -> Unit = {},
) {
    suspend fun send(deviceId: String?, payload: String): CommandResult {
        val device = deviceId?.let { devices.get(it) } ?: return CommandResult.Failure("This device no longer exists")
        return send(device, payload)
    }

    suspend fun send(device: Device, payload: String): CommandResult = withContext(Dispatchers.IO) {
        val result = try {
            val endpoint = device.host?.let { host ->
                val port = device.port ?: return@withContext CommandResult.Failure("No port configured")
                LocalEndpoint(LocalNetworkPolicy.requireLocal(host), port, device.useTls)
            }
            factory.create(DeviceConnection(device.protocolId, endpoint, credentials.get(device.id))) { renewed ->
                credentials.put(device.id, renewed)
            }.send(payload)
        } catch (e: NonLocalDestinationException) {
            CommandResult.Failure("Blocked: ${device.host} is not on your local network")
        } catch (e: java.net.UnknownHostException) {
            CommandResult.Failure("Could not find ${device.host} on the local network")
        } catch (e: IllegalArgumentException) {
            CommandResult.Failure(e.message ?: "Invalid device settings")
        }
        if (result is CommandResult.Failure) log("Command to device ${device.id} failed: ${result.reason}")
        result
    }

    /** Runs an activity's steps in order. Steps whose device was deleted are skipped and reported. */
    suspend fun run(steps: List<CommandStep>): List<CommandResult> = steps.map { step ->
        val result = send(step.deviceId, step.payload)
        if (step.delayMillis > 0) delay(step.delayMillis)
        result
    }
}
