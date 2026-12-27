package io.github.rakiir.universalremote

import android.content.Context
import io.github.rakiir.universalremote.backup.BackupManager
import io.github.rakiir.universalremote.bluetooth.BluetoothRemote
import io.github.rakiir.universalremote.core.CommandManager
import io.github.rakiir.universalremote.core.DeviceDiscovery
import io.github.rakiir.universalremote.core.DeviceManager
import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.data.AppDatabase
import io.github.rakiir.universalremote.data.AppPreferences
import io.github.rakiir.universalremote.data.CatalogRepository
import io.github.rakiir.universalremote.data.RoomDeviceStore
import io.github.rakiir.universalremote.diagnostics.AppLog
import io.github.rakiir.universalremote.discovery.NsdBrowser
import io.github.rakiir.universalremote.protocols.ProtocolRegistry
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
    private val deviceStore = RoomDeviceStore(database.devices())
    val devices = DeviceManager(deviceStore, credentials, catalog::protocol)
    val commands = CommandManager(deviceStore, credentials, ProtocolRegistry(httpClient, bluetooth = bluetooth), log = { AppLog.w(it) })
    val pairing = TvPairing(httpClient)
    val nsd = NsdBrowser(appContext)
    val discovery = DeviceDiscovery(httpClient, nsd)
    val backup = BackupManager(database, preferences, credentials, appContext.contentResolver)
}
