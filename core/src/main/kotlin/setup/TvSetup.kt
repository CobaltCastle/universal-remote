package io.github.rakiir.universalremote.core.setup

import io.github.rakiir.universalremote.core.CommandManager
import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.DeviceManager
import io.github.rakiir.universalremote.core.discovery.DeviceMatcher
import io.github.rakiir.universalremote.core.discovery.KnownDevice
import io.github.rakiir.universalremote.core.discovery.Sameness
import io.github.rakiir.universalremote.core.ir.IrBlaster
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.SavedConnection
import io.github.rakiir.universalremote.models.catalog.CompatibleIrProfile
import io.github.rakiir.universalremote.models.catalog.CompatibleProtocol
import io.github.rakiir.universalremote.models.catalog.TelevisionDatabase
import io.github.rakiir.universalremote.models.catalog.TvSelection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.util.UUID

data class SetupState(
    val selection: TvSelection? = null,
    val search: SearchProgress = SearchProgress(),
    /** The device on the network the user picked. */
    val picked: FoundTv? = null,
    /** Set devices [picked] might already be. The user has to answer before anything is saved. */
    val possibleDuplicates: List<Device> = emptyList(),
    val advice: SetupAdvice? = null,
    val infrared: IrTestState? = null,
    /** The device being set up, once it exists. Further connections are added to it. */
    val device: Device? = null,
)

sealed interface SetupResult {
    data class Saved(val deviceId: String, val connectionId: String, val needsPairing: Boolean) : SetupResult
    data class Problem(val reason: String) : SetupResult
}

/**
 * The guided setup of a television: manufacturer, model, search, connection.
 * It contains no screen and no protocol. The UI shows [state] and calls the
 * functions; what a TV can do comes from the database and the drivers.
 */
class TvSetup(
    val database: TelevisionDatabase,
    private val finder: TvFinder,
    private val advisor: ConnectionAdvisor,
    private val devices: DeviceManager,
    private val commands: CommandManager,
    private val blaster: IrBlaster,
    /** Set to add a connection to a device that exists already. */
    existing: Device? = null,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(
        SetupState(device = existing, selection = existing?.manufacturerId?.let { database.identify(it, existing.modelNumber) }
            ?.let { selection -> selection.copy(family = selection.family ?: database.catalog.modelFamilies.firstOrNull { it.id == existing.familyId }) }),
    )
    val state: StateFlow<SetupState> = _state.asStateFlow()
    private var tester: IrCodeTester? = null

    /** Goes on with a TV. An unknown model, or none, is fine: then everything the manufacturer uses is tried. */
    fun select(manufacturerId: String, modelNumber: String? = null, familyId: String? = null) {
        val identified = database.identify(manufacturerId, modelNumber) ?: return
        val family = database.catalog.modelFamilies.firstOrNull { it.id == familyId && it.manufacturerId == manufacturerId }
        val selection = if (family == null) identified else TvSelection(identified.manufacturer, identified.modelNumber, family)
        tester = null
        _state.update { SetupState(selection = selection, device = it.device) }
    }

    /** Back to choosing a manufacturer and model. */
    fun clearSelection() { tester = null; _state.update { SetupState(device = it.device) } }

    /** Back to the list of devices that were found. */
    fun unpick() {
        tester = null
        _state.update { it.copy(picked = null, possibleDuplicates = emptyList(), advice = null, infrared = null) }
    }

    /** Searches once. Cancel the coroutine to stop. */
    suspend fun search() {
        val selection = state.value.selection ?: return
        finder.find(database, selection, devices.devices.first()).collect { progress -> _state.update { it.copy(search = progress) } }
    }

    /** Uses an address the user typed. Returns what is wrong, or null. */
    suspend fun useAddress(host: String): String? {
        val selection = state.value.selection ?: return "Choose a manufacturer first"
        return when (val result = finder.at(host.trim(), database, selection, devices.devices.first())) {
            is AddressResult.Nothing -> result.reason
            is AddressResult.Found -> { pick(result.tv); null }
        }
    }

    /** The user says which of the devices found is the TV; null to go on without the network. */
    suspend fun pick(found: FoundTv?) {
        val selection = state.value.selection ?: return
        val saved = devices.devices.first()
        val current = state.value.device
        val known = found?.known
        val candidates = if (current != null) emptyList() else (known as? KnownDevice.Possible)?.deviceIds.orEmpty()
        _state.update {
            it.copy(
                picked = found,
                possibleDuplicates = saved.filter { device -> device.id in candidates },
                device = current ?: (known as? KnownDevice.Confirmed)?.let { match -> saved.firstOrNull { d -> d.id == match.deviceId } },
                advice = advisor.advise(database, selection, found),
            )
        }
    }

    /** Whether a device that is not set up yet can be made to react, which takes a protocol without pairing. */
    fun canIdentify(found: FoundTv): Boolean = found.protocols.any { !it.protocol.requiresCredentials }

    /** Turns the volume of one of the devices up a step, so that the user can see which TV it is. */
    suspend fun identify(found: FoundTv): CommandResult {
        val option = found.protocols.firstOrNull { !it.protocol.requiresCredentials } ?: return CommandResult.Failure("Pair this TV first")
        val service = found.device.service(option.protocol.id) ?: return CommandResult.Failure("This TV no longer answers")
        val command = CommandManager.HARMLESS_COMMANDS.firstNotNullOfOrNull { id -> option.commands.commands.firstOrNull { it.id == id } }
            ?: return CommandResult.Failure("This TV has no command that is safe to try")
        val connection = SavedConnection("test", option.protocol.id, service.address.hostAddress, service.port, commandSetId = option.commands.id)
        return commands.send(Device("test", "test", CATEGORY, connections = listOf(connection)), connection, command.payload)
    }

    /** Answers whether the picked TV is one that is already set up. Null means it is another one. */
    suspend fun resolveDuplicate(deviceId: String?): String? {
        val found = state.value.picked ?: return null
        if (deviceId != null) {
            devices.confirmSame(deviceId, found.device)?.let { return it }
        }
        val device = deviceId?.let { id -> devices.devices.first().firstOrNull { it.id == id } }
        _state.update { it.copy(possibleDuplicates = emptyList(), device = device) }
        return null
    }

    /** A name that tells several TVs of the same kind apart. The user can change it. */
    suspend fun suggestedName(): String {
        state.value.device?.let { return it.name }
        val base = state.value.selection?.manufacturer?.name.orEmpty().let { if (it.contains("TV")) it else "$it TV" }.trim()
        val taken = devices.devices.first().map { it.name.lowercase() }
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { it.lowercase() !in taken }
    }

    suspend fun saveNetwork(option: NetworkOption, name: String): SetupResult {
        val tls = option.compatible.driver?.controlPorts?.firstOrNull { it.port == option.service.port }?.tls ?: false
        val service = option.service
        return save(name, option.compatible.protocol.id, prefer = true) { id ->
            SavedConnection(
                id, option.compatible.protocol.id, service.address.hostAddress, service.port, tls, option.compatible.commands.id,
                descriptionLocation = service.descriptionLocation, discoveredName = service.name, discoveredModel = service.model,
                lastSeenAtEpochMillis = now(),
            )
        }
    }

    suspend fun saveBluetooth(compatible: CompatibleProtocol, name: String): SetupResult =
        save(name, compatible.protocol.id, prefer = false) { SavedConnection(it, compatible.protocol.id, commandSetId = compatible.commands.id) }

    /** Starts testing the suggested infrared profiles, or one the user chose from the whole list. */
    fun testInfrared(chosen: CompatibleIrProfile? = null) {
        if (!blaster.isAvailable) return
        val profiles = chosen?.let { listOf(it) } ?: state.value.advice?.infrared.orEmpty()
        tester = IrCodeTester(profiles.filter { blaster.supports(it.profile.carrierHz) }) { profile, command ->
            val connection = SavedConnection("test", profile.commands.protocolId, commandSetId = profile.commands.id)
            commands.send(Device("test", "test", CATEGORY, connections = listOf(connection)), connection, command.payload)
        }
        publishTest()
    }

    suspend fun sendTest() { tester?.send(); publishTest() }
    fun answerTest(answer: IrAnswer) { tester?.answer(answer); publishTest() }
    fun otherTestCommand() { tester?.otherCommand(); publishTest() }
    fun restartTest() { tester?.restart(); publishTest() }
    fun stopTest() { tester = null; publishTest() }

    private fun publishTest() = _state.update { it.copy(infrared = tester?.state) }

    /** Saves the infrared profile being tested. If the user did not see it work, that is what is recorded. */
    suspend fun saveInfrared(name: String): SetupResult {
        val test = state.value.infrared ?: return SetupResult.Problem("Choose an infrared profile first")
        return save(name, test.profile.commands.protocolId, prefer = false) { id ->
            SavedConnection(
                id, test.profile.commands.protocolId, commandSetId = test.profile.commands.id, irProfileId = test.profile.profile.id,
                confirmedAtEpochMillis = if (test.confirmed) now() else null,
            )
        }
    }

    private suspend fun save(name: String, protocolId: String, prefer: Boolean, build: (String) -> SavedConnection): SetupResult {
        val current = state.value
        val selection = current.selection ?: return SetupResult.Problem("Choose a manufacturer first")
        if (current.possibleDuplicates.isNotEmpty()) return SetupResult.Problem("Say first whether this is a TV you already set up")
        val existing = current.device?.let { known -> devices.devices.first().firstOrNull { it.id == known.id } }
        val found = current.picked?.device?.takeIf { it.service(protocolId) != null }
        if (existing != null && found != null && DeviceMatcher.compare(existing.identifiers, found.identifiers) == Sameness.DIFFERENT) {
            return SetupResult.Problem("This is another device than ${existing.name}. Set it up as a new TV.")
        }
        val previous = existing?.connections?.firstOrNull { it.protocolId == protocolId }
        val connection = build(previous?.id ?: newId())
        val claimed = devices.devices.first().filter { it.id != existing?.id }.flatMap { it.identifiers }.toSet()
        val identifiers = found?.identifiers.orEmpty().filter { !it.kind.isStable || it !in claimed }
        val base = existing ?: Device(
            newId(), name.trim(), CATEGORY, selection.manufacturer.id,
            familyId = selection.family?.id, modelNumber = selection.modelNumber ?: found?.model,
        )
        val device = base.copy(
            familyId = base.familyId ?: selection.family?.id,
            modelNumber = base.modelNumber ?: selection.modelNumber,
            identifiers = base.identifiers + identifiers,
        ).with(connection, preferred = prefer || previous?.id == base.preferred?.id)
        devices.save(device)?.let { return SetupResult.Problem(it) }
        _state.update { it.copy(device = device) }
        return SetupResult.Saved(device.id, connection.id, devices.needsPairing(connection))
    }

    private companion object {
        const val CATEGORY = "tv"
    }
}
