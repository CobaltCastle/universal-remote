package io.github.rakiir.universalremote.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.rakiir.universalremote.AppContainer
import io.github.rakiir.universalremote.UniversalRemoteApp
import io.github.rakiir.universalremote.bluetooth.BluetoothHost
import io.github.rakiir.universalremote.bluetooth.BluetoothReadiness
import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.ConnectionResult
import io.github.rakiir.universalremote.core.Rediscovery
import io.github.rakiir.universalremote.core.backup.BackupDocument
import io.github.rakiir.universalremote.core.backup.PasswordCrypto
import io.github.rakiir.universalremote.core.bluetooth.BluetoothAddress
import io.github.rakiir.universalremote.core.discovery.DeviceMatcher
import io.github.rakiir.universalremote.core.discovery.FoundDevice
import io.github.rakiir.universalremote.core.discovery.KnownDevice
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalNetworkPolicy
import io.github.rakiir.universalremote.data.ActivityEntity
import io.github.rakiir.universalremote.data.ActivityStepEntity
import io.github.rakiir.universalremote.data.DeviceCommandEntity
import io.github.rakiir.universalremote.data.RemoteButtonEntity
import io.github.rakiir.universalremote.data.RemoteLayoutEntity
import io.github.rakiir.universalremote.data.ThemeMode
import io.github.rakiir.universalremote.data.UserSettings
import io.github.rakiir.universalremote.diagnostics.AppLog
import io.github.rakiir.universalremote.models.CommandStep
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.DeviceIdentifier
import io.github.rakiir.universalremote.models.RemoteCommand
import io.github.rakiir.universalremote.models.SavedConnection
import io.github.rakiir.universalremote.protocols.Protocols
import io.github.rakiir.universalremote.protocols.bluetooth.BluetoothException
import io.github.rakiir.universalremote.protocols.common.PairingResult
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Where pairing with a TV stands, for the pairing screen. */
sealed interface PairingState {
    data object Idle : PairingState
    data object Working : PairingState
    /** The TV shows a code that has to be typed in. */
    data object CodeNeeded : PairingState
    data object Done : PairingState
    data class Failed(val reason: String) : PairingState
}

class AppViewModel(private val c: AppContainer) : ViewModel() {

    private fun <T> Flow<T>.state(initial: T): StateFlow<T> =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    val settings = c.preferences.settings.state(UserSettings())
    val devices = c.devices.devices.state(emptyList())
    val remotes = c.database.remotes().observeLayouts().state(emptyList())
    val activities = c.database.activities().observeActivities().state(emptyList())
    val manufacturers = c.catalog.manufacturers.state(emptyList())
    val models = c.catalog.models.state(emptyList())
    val protocols = c.catalog.protocols.state(emptyList())
    val categories = c.catalog.categories.state(emptyList())

    private val _messages = MutableStateFlow<String?>(null)
    val messages: StateFlow<String?> = _messages.asStateFlow()
    fun messageShown() { _messages.value = null }
    private fun say(text: String) { _messages.value = text }
    fun notify(text: String) = say(text)

    init {
        viewModelScope.launch {
            runCatching { c.catalog.ensureSeeded() }.onFailure { AppLog.w("Catalog could not be loaded", it) }
            if (!c.preferences.settings.first().demoDeviceCreated && c.database.devices().all().isEmpty()) {
                c.devices.save(
                    Device(UUID.randomUUID().toString(), "Demo TV", "tv", "demo", "demo-tv")
                        .with(SavedConnection(UUID.randomUUID().toString(), Protocols.DEMO)),
                )
            }
            c.preferences.setDemoDeviceCreated()
        }
    }

    // ---- Devices --------------------------------------------------------

    fun device(id: String) = c.devices.device(id)

    /** Catalog commands for the device's preferred connection, followed by the user's own commands. */
    fun commandsFor(device: Device): Flow<List<RemoteCommand>> = flow {
        val fromCatalog = device.preferred?.let { c.catalog.commands(device, it) }.orEmpty()
        val protocols = device.connections.map { it.protocolId }
        emitAll(c.database.devices().observeCommands(device.id).map { custom ->
            fromCatalog.map { RemoteCommand(it.id, it.label, it.payload, custom = false) } +
                custom.filter { it.protocolId == null || it.protocolId in protocols }.map { RemoteCommand(it.id, it.label, it.payload, custom = true) }
        })
    }

    /** Saves a device; [onSaved] receives whether [connection] has to be paired before it can be used. */
    fun saveDevice(device: Device, connection: SavedConnection, credential: String?, onSaved: (Boolean) -> Unit) = viewModelScope.launch {
        val problem = c.devices.save(device, credential?.let { mapOf(connection.id to it) }.orEmpty())
        if (problem != null) { say(problem); return@launch }
        val needsPairing = c.devices.needsPairing(connection)
        onSaved(needsPairing)
        if (!needsPairing) learnIdentity(device.id, connection.id)
    }

    fun rename(device: Device, onSaved: () -> Unit) = viewModelScope.launch {
        val problem = c.devices.save(device)
        if (problem != null) say(problem) else onSaved()
    }

    /** Asks a device that was just added who it is, so that it is recognised if its address changes. */
    private suspend fun learnIdentity(deviceId: String, connectionId: String) {
        val connection = c.devices.device(deviceId).first()?.connection(connectionId) ?: return
        c.devices.identified(deviceId, identifiers(connection))
    }

    private suspend fun identifiers(connection: SavedConnection): Set<DeviceIdentifier> = withContext(Dispatchers.IO) {
        val host = connection.host?.takeUnless(BluetoothAddress::isValid) ?: return@withContext emptySet()
        val port = connection.port ?: return@withContext emptySet()
        runCatching {
            c.identity.identify(connection.protocolId, LocalEndpoint(LocalNetworkPolicy.requireLocal(host), port, connection.useTls), connection.descriptionLocation)
        }.getOrNull()?.identifiers.orEmpty()
    }

    fun hasCredential(connectionId: String, onResult: (Boolean) -> Unit) =
        viewModelScope.launch { onResult(c.credentials.has(connectionId)) }

    // ---- Connections of a device ------------------------------------------

    private val _checks = MutableStateFlow<Map<String, String>>(emptyMap())
    /** What the last check of each connection showed, by connection id. */
    val checks: StateFlow<Map<String, String>> = _checks.asStateFlow()

    fun prefer(device: Device, connectionId: String) = viewModelScope.launch { c.devices.prefer(device.id, connectionId) }

    fun removeConnection(device: Device, connectionId: String) = viewModelScope.launch {
        c.devices.removeConnection(device.id, connectionId)
        say("Connection removed. ${device.name} was kept.")
    }

    /** Checks whether a connection works, without making the device do anything. */
    fun check(device: Device, connection: SavedConnection) = viewModelScope.launch {
        fun show(text: String) { _checks.value += connection.id to text }
        show("Checking…")
        when (val result = c.commands.connect(device, connection)) {
            is ConnectionResult.Failed -> show(result.reason)
            is ConnectionResult.NeedsPairing -> show(result.reason)
            ConnectionResult.Unverified -> show("Ready. The app cannot tell from here whether ${device.name} reacts: try a button.")
            ConnectionResult.Connected -> {
                val all = c.catalog.commands(device, connection).size
                val supported = c.commands.supportedCommands(device, connection).size
                show("Connected. " + if (supported < all) "The device knows $supported of $all buttons." else "All $all buttons are available.")
            }
        }
    }

    /** Makes the device react visibly. [onSent] is called if the command left the phone. */
    fun identify(device: Device, connection: SavedConnection, onSent: () -> Unit) = viewModelScope.launch {
        val result = c.commands.identify(device, connection)
        report(result)
        if (result == CommandResult.Success) onSent()
    }

    fun confirmConnection(device: Device, connectionId: String) = viewModelScope.launch { c.devices.confirmed(device.id, connectionId) }

    fun toggleFavorite(device: Device) = viewModelScope.launch { c.devices.toggleFavorite(device) }

    fun deleteDevice(id: String) = viewModelScope.launch {
        c.devices.delete(id)
        say("Device deleted. Remotes and activities that used it were kept.")
    }

    fun addCustomCommand(deviceId: String, label: String, payload: String) = viewModelScope.launch {
        if (label.isBlank() || payload.isBlank()) { say("Enter a name and a command"); return@launch }
        val protocolId = c.devices.device(deviceId).first()?.preferred?.protocolId
        c.database.devices().upsertCommand(DeviceCommandEntity(UUID.randomUUID().toString(), deviceId, label.trim(), payload.trim(), protocolId))
    }

    fun deleteCustomCommand(id: String) = viewModelScope.launch { c.database.devices().deleteCommand(id) }

    fun send(device: Device, payload: String) = viewModelScope.launch {
        report(c.commands.send(device, payload))
    }

    fun send(deviceId: String?, payload: String) = viewModelScope.launch {
        report(c.commands.send(deviceId, payload))
    }

    private fun report(result: CommandResult) {
        if (result is CommandResult.Failure) say(result.reason)
    }

    // ---- Pairing --------------------------------------------------------

    private val _pairing = MutableStateFlow<PairingState>(PairingState.Idle)
    val pairing: StateFlow<PairingState> = _pairing.asStateFlow()
    private var pairingJob: Job? = null
    private var codeRequest: PairingResult.PinRequired? = null

    /** [key] is the pre-shared key for TVs that use one. */
    fun startPairing(device: Device, connection: SavedConnection, key: String? = null) = pair(device, connection) {
        val address = withContext(Dispatchers.IO) { LocalNetworkPolicy.requireLocal(connection.host.orEmpty()) }
        c.pairing.start(connection.protocolId, address, key)
    }

    fun submitPairingCode(device: Device, connection: SavedConnection, code: String) {
        val request = codeRequest ?: return
        pair(device, connection, keepRequest = true) {
            request.finish(code).also { if (it is PairingResult.Failed) request.cancel() }
        }
    }

    private fun pair(device: Device, connection: SavedConnection, keepRequest: Boolean = false, step: suspend () -> PairingResult) {
        if (!keepRequest) cancelPairing()
        _pairing.value = PairingState.Working
        pairingJob = viewModelScope.launch {
            val result = try {
                step()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PairingResult.Failed("Could not find ${connection.host} on the local network")
            }
            codeRequest = result as? PairingResult.PinRequired
            _pairing.value = when (result) {
                is PairingResult.PinRequired -> PairingState.CodeNeeded
                is PairingResult.Failed -> PairingState.Failed(result.reason)
                is PairingResult.Paired -> {
                    // Approved on the TV itself, so whatever answers there now is this TV.
                    val told = identifiers(connection.copy(port = result.endpoint.port, useTls = result.endpoint.useTls))
                    c.devices.paired(
                        device.id, connection.id, result.endpoint.port, result.endpoint.useTls, result.credential.encode(), result.identifiers + told,
                    )
                    PairingState.Done
                }
            }
        }
    }

    fun cancelPairing() {
        pairingJob?.cancel()
        codeRequest?.let { request -> viewModelScope.launch { request.cancel() } }
        codeRequest = null
        _pairing.value = PairingState.Idle
    }

    // ---- Bluetooth ------------------------------------------------------

    private val _bluetooth = MutableStateFlow(c.bluetooth.readiness())
    val bluetooth: StateFlow<BluetoothReadiness> = _bluetooth.asStateFlow()

    fun bluetoothHosts(): Flow<List<BluetoothHost>> = c.bluetooth.hosts()
    fun bluetoothPhoneName(): String? = c.bluetooth.phoneName()

    /** Checks again what is missing. If nothing is, the TV can find this phone as a remote from now on. */
    fun refreshBluetooth() {
        _bluetooth.value = c.bluetooth.readiness()
        if (_pairing.value == PairingState.Working || _pairing.value == PairingState.Done) return
        cancelPairing()
        if (_bluetooth.value != BluetoothReadiness.READY) return
        pairingJob = viewModelScope.launch {
            try {
                c.bluetooth.prepare()
            } catch (e: BluetoothException) {
                _pairing.value = PairingState.Failed(e.message.orEmpty())
            }
        }
    }

    /** Connects to the paired device the user picked and remembers it for [device]. */
    fun chooseBluetoothHost(device: Device, connection: SavedConnection, address: String) {
        cancelPairing()
        _pairing.value = PairingState.Working
        pairingJob = viewModelScope.launch {
            _pairing.value = try {
                c.bluetooth.connect(address)
                c.devices.bluetoothPaired(device.id, connection.id, address)
                PairingState.Done
            } catch (e: BluetoothException) {
                PairingState.Failed(e.message.orEmpty())
            }
        }
    }

    // ---- Discovery ------------------------------------------------------

    /** A device a search found. [known] says whether it is one the user already has. */
    data class Discovered(val found: FoundDevice, val known: KnownDevice)

    private val _discovered = MutableStateFlow<List<Discovered>>(emptyList())
    val discovered: StateFlow<List<Discovered>> = _discovered.asStateFlow()
    private val _discovering = MutableStateFlow(false)
    val discovering: StateFlow<Boolean> = _discovering.asStateFlow()
    private val _discoveryProblem = MutableStateFlow<String?>(null)
    /** Why the phone could not search at all, for example because the system blocks the local network. */
    val discoveryProblem: StateFlow<String?> = _discoveryProblem.asStateFlow()
    private var discoveryJob: Job? = null

    fun isOnLocalNetwork() = c.nsd.isOnLocalNetwork()

    fun startDiscovery() {
        discoveryJob?.cancel()
        _discovered.value = emptyList()
        _discoveryProblem.value = null
        discoveryJob = viewModelScope.launch {
            _discovering.value = true
            try {
                c.finder.devices(c.catalog.televisions()).collect { search ->
                    val saved = c.devices.devices.first()
                    _discovered.value = search.found.map { Discovered(it, DeviceMatcher.match(it, saved, search.found)) }
                    _discoveryProblem.value = search.problem
                }
                followMovedDevices()
            } finally {
                _discovering.value = false
            }
        }
    }

    /** Devices that proved to be ones the user has are updated once the search is complete, when a second claim would have shown. */
    private suspend fun followMovedDevices() {
        val moved = _discovered.value.mapNotNull { (found, known) ->
            (known as? KnownDevice.Confirmed)?.deviceId?.takeIf { c.devices.rediscovered(it, found) == Rediscovery.MOVED }
        }
        val names = c.devices.devices.first().filter { it.id in moved }.map { it.name }
        if (names.isNotEmpty()) say("Address updated: ${names.joinToString()}")
    }

    /** The user says that a found device is one they have. */
    fun confirmSame(deviceId: String, found: FoundDevice, onDone: (Device) -> Unit) = viewModelScope.launch {
        val problem = c.devices.confirmSame(deviceId, found)
        if (problem != null) { say(problem); return@launch }
        _discovered.value = _discovered.value.map { if (it.found == found) it.copy(known = KnownDevice.Confirmed(deviceId)) else it }
        c.devices.device(deviceId).first()?.let(onDone)
    }

    fun stopDiscovery() { discoveryJob?.cancel() }

    // ---- Custom remotes ---------------------------------------------------

    fun layout(id: String) = c.database.remotes().observeLayout(id)
    fun buttons(layoutId: String) = c.database.remotes().observeButtons(layoutId)

    fun createRemote(name: String, onCreated: (String) -> Unit) = viewModelScope.launch {
        val id = UUID.randomUUID().toString()
        c.database.remotes().upsertLayout(RemoteLayoutEntity(id, name.ifBlank { "My remote" }))
        onCreated(id)
    }

    fun updateRemote(layout: RemoteLayoutEntity) = viewModelScope.launch { c.database.remotes().upsertLayout(layout) }
    fun deleteRemote(id: String) = viewModelScope.launch { c.database.remotes().deleteLayout(id) }

    private val buttonWrites = Mutex()

    /** Adds buttons or saves changes to them. One write at a time, so that the last change is the one that stays. */
    fun saveButtons(buttons: List<RemoteButtonEntity>) = viewModelScope.launch {
        buttonWrites.withLock { c.database.remotes().upsertButtons(buttons) }
    }
    fun deleteButtons(ids: List<String>) = viewModelScope.launch { c.database.remotes().deleteButtons(ids) }

    // ---- Activities -------------------------------------------------------

    fun activity(id: String) = c.database.activities().observeActivity(id)
    fun steps(activityId: String) = c.database.activities().observeSteps(activityId)

    fun createActivity(name: String, onCreated: (String) -> Unit) = viewModelScope.launch {
        val id = UUID.randomUUID().toString()
        c.database.activities().upsertActivity(ActivityEntity(id, name.ifBlank { "My activity" }))
        onCreated(id)
    }

    fun updateActivity(activity: ActivityEntity) = viewModelScope.launch { c.database.activities().upsertActivity(activity) }
    fun deleteActivity(id: String) = viewModelScope.launch { c.database.activities().deleteActivity(id) }

    fun addStep(activityId: String, position: Int, device: Device, command: RemoteCommand, delayMillis: Long) =
        viewModelScope.launch {
            c.database.activities().upsertStep(
                ActivityStepEntity(UUID.randomUUID().toString(), activityId, position, device.id, command.label,
                    command.payload, delayMillis.coerceIn(0, 60_000)),
            )
        }

    fun deleteStep(id: String) = viewModelScope.launch { c.database.activities().deleteStep(id) }

    fun runActivity(activityId: String) = viewModelScope.launch {
        val results = c.commands.run(
            c.database.activities().steps(activityId).sortedBy { it.position }
                .map { CommandStep(it.deviceId, it.commandPayload, it.delayMillis) },
        )
        val failed = results.count { it is CommandResult.Failure }
        say(if (failed == 0) "Activity finished" else "$failed of ${results.size} steps failed")
    }

    // ---- Settings, backup and restore -----------------------------------

    private val _catalogVersion = MutableStateFlow<Int?>(null)
    val catalogVersion: StateFlow<Int?> = _catalogVersion.asStateFlow()
    fun loadCatalogVersion() = viewModelScope.launch { _catalogVersion.value = c.catalog.catalog().catalogVersion }

    fun importCatalog(uri: Uri) = viewModelScope.launch {
        runCatching { c.catalog.import(uri) }
            .onSuccess { _catalogVersion.value = it; say("Device database updated to version $it") }
            .onFailure { AppLog.w("Catalog import failed", it); say("Not imported: ${it.message?.lineSequence()?.first()}") }
    }

    fun setTheme(mode: ThemeMode) = viewModelScope.launch { c.preferences.setThemeMode(mode) }
    fun setHaptics(on: Boolean) = viewModelScope.launch { c.preferences.setHapticFeedback(on) }

    fun export(uri: Uri, password: String?) = viewModelScope.launch {
        if (password != null && password.length < PasswordCrypto.MIN_PASSWORD_LENGTH) {
            say("The backup password needs at least ${PasswordCrypto.MIN_PASSWORD_LENGTH} characters"); return@launch
        }
        runCatching { c.backup.export(uri, password?.toCharArray()) }
            .onSuccess { say(if (password != null) "Exported with encrypted credentials" else "Exported (credentials not included)") }
            .onFailure { AppLog.w("Export failed", it); say("Export failed: ${it.message}") }
    }

    private val _pendingImport = MutableStateFlow<BackupDocument?>(null)
    val pendingImport: StateFlow<BackupDocument?> = _pendingImport.asStateFlow()

    fun readImport(uri: Uri) = viewModelScope.launch {
        runCatching { c.backup.readDocument(uri) }
            .onSuccess { _pendingImport.value = it }
            .onFailure { say(it.message ?: "Could not read the backup") }
    }

    fun cancelImport() { _pendingImport.value = null }

    fun confirmImport(password: String?) = viewModelScope.launch {
        val document = _pendingImport.value ?: return@launch
        runCatching { c.backup.import(document, password?.toCharArray()) }
            .onSuccess {
                _pendingImport.value = null
                say(buildString {
                    append("Imported ${it.devices} devices, ${it.remotes} remotes, ${it.activities} activities")
                    if (it.credentials > 0) append(" and ${it.credentials} credentials")
                    if (it.credentialsSkipped) append(". Credentials were skipped (no password)")
                })
            }
            .onFailure { say(it.message ?: "Import failed") }
    }

    fun exportDiagnostics(uri: Uri, resolver: android.content.ContentResolver) = viewModelScope.launch {
        runCatching {
            withContext(Dispatchers.IO) {
                resolver.openOutputStream(uri, "wt")?.use { it.write(AppLog.snapshot().toByteArray()) }
            }
        }.onSuccess { say("Diagnostics saved") }.onFailure { say("Could not save diagnostics") }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as UniversalRemoteApp
                AppViewModel(app.container)
            }
        }
    }
}
