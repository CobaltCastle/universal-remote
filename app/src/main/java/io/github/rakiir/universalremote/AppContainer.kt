package io.github.rakiir.universalremote

import android.content.Context
import io.github.rakiir.universalremote.backup.BackupManager
import io.github.rakiir.universalremote.bluetooth.BluetoothReadiness
import io.github.rakiir.universalremote.bluetooth.BluetoothRemote
import io.github.rakiir.universalremote.core.CommandManager
import io.github.rakiir.universalremote.core.DeviceDiscovery
import io.github.rakiir.universalremote.core.DeviceManager
import io.github.rakiir.universalremote.core.IdentityGuard
import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.core.setup.ConnectionAdvisor
import io.github.rakiir.universalremote.core.setup.TvFinder
import io.github.rakiir.universalremote.core.setup.TvSetup
import io.github.rakiir.universalremote.data.AppDatabase
import io.github.rakiir.universalremote.data.AppPreferences
import io.github.rakiir.universalremote.data.CatalogRepository
import io.github.rakiir.universalremote.data.RoomDeviceStore
import io.github.rakiir.universalremote.diagnostics.AppLog
import io.github.rakiir.universalremote.discovery.NsdBrowser
import io.github.rakiir.universalremote.infrared.PhoneIrBlaster
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.protocols.ProtocolRegistry
import io.github.rakiir.universalremote.protocols.TvIdentityProbe
import io.github.rakiir.universalremote.protocols.TvPairing
import io.github.rakiir.universalremote.security.CredentialStore

/** Manual dependency wiring: no DI framework, no reflection, nothing hidden. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val database = AppDatabase.create(appContext)
    val preferences = AppPreferences(appContext)
    val catalog = CatalogRepository(appContext, database, preferences)
    val credentials = CredentialStore(database.credentials())
    val httpClient = LocalHttpClient()
    val bluetooth = BluetoothRemote(appContext)
    val infrared = PhoneIrBlaster(appContext)
    val identity = TvIdentityProbe()
    private val deviceStore = RoomDeviceStore(database.devices())
    val devices = DeviceManager(deviceStore, credentials, identity, protocol = catalog::protocol)
    val commands = CommandManager(
        deviceStore, credentials, ProtocolRegistry(httpClient, bluetooth = bluetooth, infrared = infrared),
        catalog, IdentityGuard(identity), log = { AppLog.w(it) },
    )
    val pairing = TvPairing(httpClient)
    val nsd = NsdBrowser(appContext)
    val discovery = DeviceDiscovery(httpClient, nsd)
    val finder = TvFinder({ protocols, onProblem -> discovery.discover(protocols, onProblem = onProblem) }, identity)
    val backup = BackupManager(database, preferences, credentials, appContext.contentResolver)

    /** A guided setup of a TV, or of a further connection for the [existing] device. */
    suspend fun tvSetup(existing: Device?) = TvSetup(
        catalog.televisions(), finder,
        ConnectionAdvisor(infrared, bluetoothAvailable = bluetooth.readiness() != BluetoothReadiness.UNSUPPORTED),
        devices, commands, infrared, existing,
    )
}
