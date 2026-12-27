package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.core.bluetooth.BluetoothAddress
import io.github.rakiir.universalremote.core.discovery.Sameness
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalNetworkPolicy
import io.github.rakiir.universalremote.core.net.NonLocalDestinationException
import io.github.rakiir.universalremote.models.CommandStep
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.SavedConnection
import io.github.rakiir.universalremote.models.catalog.CommandDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Which commands a connection has. The app implements it with the catalog and the user's own commands. */
interface CommandSource {
    suspend fun commands(device: Device, connection: SavedConnection): List<CommandDefinition>

    /** The protocol a command of the user's own was written for, or null if it is not one. */
    suspend fun customCommandProtocol(deviceId: String, payload: String): String?

    companion object {
        val NONE = object : CommandSource {
            override suspend fun commands(device: Device, connection: SavedConnection) = emptyList<CommandDefinition>()
            override suspend fun customCommandProtocol(deviceId: String, payload: String): String? = null
        }
    }
}

/** Turns a stored device plus a command payload into a direct local-network request, a Bluetooth key press or an infrared signal. */
class CommandManager(
    private val devices: DeviceStore,
    private val credentials: DeviceCredentials,
    private val factory: RemoteDeviceFactory,
    private val commands: CommandSource = CommandSource.NONE,
    private val guard: IdentityGuard? = null,
    private val log: (String) -> Unit = {},
) {
    suspend fun send(deviceId: String?, payload: String): CommandResult {
        val device = deviceId?.let { devices.get(it) } ?: return CommandResult.Failure("This device no longer exists")
        return send(device, payload)
    }

    suspend fun send(device: Device, payload: String): CommandResult {
        val (connection, translated) = route(device, payload) ?: return CommandResult.Failure("This device has no connection. Open it and add one.")
        return send(device, connection, translated)
    }

    /** Sends over one particular connection, whichever is preferred. */
    suspend fun send(device: Device, connection: SavedConnection, payload: String): CommandResult {
        val result = when (val opened = open(device, connection)) {
            is Opened.Refused -> CommandResult.Failure(opened.reason)
            is Opened.Ready -> withContext(Dispatchers.IO) { opened.device.send(payload) }
        }
        if (result is CommandResult.Failure) log("Command to device ${device.id} failed: ${result.reason}")
        return result
    }

    /** Checks a connection without making the device do anything. */
    suspend fun connect(device: Device, connection: SavedConnection): ConnectionResult = when (val opened = open(device, connection)) {
        is Opened.Refused -> ConnectionResult.Failed(opened.reason)
        is Opened.Ready -> withContext(Dispatchers.IO) { opened.device.connect() }
    }

    suspend fun disconnect(device: Device, connection: SavedConnection) {
        (open(device, connection) as? Opened.Ready)?.device?.disconnect()
    }

    /** The buttons that make sense on this connection: the catalog's, minus those the device says it does not know. */
    suspend fun supportedCommands(device: Device, connection: SavedConnection): List<CommandDefinition> {
        val known = commands.commands(device, connection)
        val supported = (open(device, connection) as? Opened.Ready)
            ?.let { withContext(Dispatchers.IO) { it.device.getCapabilities() } }?.supportedPayloads ?: return known
        return known.filter { it.payload in supported }
    }

    /**
     * Makes one device react visibly so that the user can tell which of several
     * it is. Only harmless commands are used, and never power.
     */
    suspend fun identify(device: Device, connection: SavedConnection): CommandResult {
        val harmless = commands.commands(device, connection).let { all ->
            HARMLESS_COMMANDS.firstNotNullOfOrNull { id -> all.firstOrNull { it.id == id } }
        } ?: return CommandResult.Failure("This connection has no command that is safe to try")
        return send(device, connection, harmless.payload)
    }

    /** Runs an activity's steps in order. Steps whose device was deleted are skipped and reported. */
    suspend fun run(steps: List<CommandStep>): List<CommandResult> = steps.map { step ->
        val result = send(step.deviceId, step.payload)
        if (step.delayMillis > 0) delay(step.delayMillis)
        result
    }

    /**
     * Picks the connection for a payload. Buttons and activities store the payload of
     * the connection that was preferred when they were made, so after the user
     * prefers another one the same button is looked up there.
     */
    private suspend fun route(device: Device, payload: String): Pair<SavedConnection, String>? {
        val preferred = device.preferred ?: return null
        if (device.connections.size == 1) return preferred to payload
        commands.customCommandProtocol(device.id, payload)?.let { protocolId ->
            val connection = preferred.takeIf { it.protocolId == protocolId } ?: device.connections.firstOrNull { it.protocolId == protocolId }
            if (connection != null) return connection to payload
        }
        val buttons = commands.commands(device, preferred)
        if (buttons.any { it.payload == payload }) return preferred to payload
        for (other in device.connections - preferred) {
            val button = commands.commands(device, other).firstOrNull { it.payload == payload } ?: continue
            return buttons.firstOrNull { it.id == button.id }?.let { preferred to it.payload } ?: (other to payload)
        }
        return preferred to payload
    }

    private sealed interface Opened {
        class Ready(val device: RemoteDevice) : Opened
        class Refused(val reason: String) : Opened
    }

    private suspend fun open(device: Device, connection: SavedConnection): Opened = withContext(Dispatchers.IO) {
        try {
            val bluetoothAddress = connection.host?.takeIf(BluetoothAddress::isValid)
            val endpoint = connection.host?.takeIf { bluetoothAddress == null }?.let { host ->
                val port = connection.port ?: return@withContext Opened.Refused("No port configured")
                LocalEndpoint(LocalNetworkPolicy.requireLocal(host), port, connection.useTls)
            }
            if (endpoint != null && guard?.check(device, connection, endpoint) == Sameness.DIFFERENT) {
                return@withContext Opened.Refused("Another device now uses the address of ${device.name}. Nothing was sent. Search for it again to update the address.")
            }
            val target = DeviceConnection(connection.protocolId, endpoint, credentials.get(connection.id), bluetoothAddress)
            Opened.Ready(factory.create(target) { renewed -> credentials.put(connection.id, renewed) })
        } catch (e: NonLocalDestinationException) {
            Opened.Refused("Blocked: ${connection.host} is not on your local network")
        } catch (e: java.net.UnknownHostException) {
            Opened.Refused("Could not find ${connection.host} on the local network")
        } catch (e: IllegalArgumentException) {
            Opened.Refused(e.message ?: "Invalid device settings")
        }
    }

    companion object {
        /** Commands anyone can undo at once and that no TV reacts to by switching off, best first. */
        val HARMLESS_COMMANDS = listOf("vol-up", "mute", "input")
    }
}
