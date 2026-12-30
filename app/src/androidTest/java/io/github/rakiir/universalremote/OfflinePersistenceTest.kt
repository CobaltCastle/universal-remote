package io.github.rakiir.universalremote

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.rakiir.universalremote.backup.BackupManager
import io.github.rakiir.universalremote.core.backup.BackupCodec
import io.github.rakiir.universalremote.data.ActivityEntity
import io.github.rakiir.universalremote.data.ActivityStepEntity
import io.github.rakiir.universalremote.data.AppDatabase
import io.github.rakiir.universalremote.data.AppPreferences
import io.github.rakiir.universalremote.data.CatalogRepository
import io.github.rakiir.universalremote.data.DeviceCommandEntity
import io.github.rakiir.universalremote.data.RemoteButtonEntity
import io.github.rakiir.universalremote.data.RemoteLayoutEntity
import io.github.rakiir.universalremote.data.RoomDeviceStore
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.DeviceIdentifier
import io.github.rakiir.universalremote.models.IdentifierKind
import io.github.rakiir.universalremote.models.SavedConnection
import io.github.rakiir.universalremote.security.CredentialStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Offline-first scenarios from the architecture spec, run on a device or
 * emulator. CI runs these with Wi-Fi and mobile data switched off.
 */
@RunWith(AndroidJUnit4::class)
class OfflinePersistenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName = "offline-test.db"
    private lateinit var db: AppDatabase

    private fun open() = Room.databaseBuilder(context, AppDatabase::class.java, dbName).build()

    @Before fun setUp() {
        context.deleteDatabase(dbName)
        db = open()
    }

    @After fun tearDown() {
        db.close()
        context.deleteDatabase(dbName)
    }

    private val tv = Device("tv", "TV", "tv", "roku", "roku-tv", createdAtEpochMillis = 1)
        .with(SavedConnection("tv-net", "roku-ecp", "192.168.1.20", 8060))
        .with(SavedConnection("tv-ir", "infrared", commandSetId = "ir-roku-tv", irProfileId = "roku-tv"))
        .copy(identifiers = setOf(DeviceIdentifier.of(IdentifierKind.SERIAL_NUMBER, "X001")!!))
    private val amp = Device("amp", "Amp", "audio", "generic", "custom-http", createdAtEpochMillis = 2)
        .with(SavedConnection("amp", "generic-http", "192.168.1.30", 80))
    private val store get() = RoomDeviceStore(db.devices())

    private suspend fun seedUserData() {
        store.save(tv)
        store.save(amp)
        db.devices().upsertCommand(DeviceCommandEntity("c1", "amp", "Power", "POST /power", "generic-http"))
        db.remotes().upsertLayout(RemoteLayoutEntity("r1", "Movie night", deviceId = "tv"))
        db.remotes().upsertButtons(listOf(
            RemoteButtonEntity("b1", "r1", 0, "Home", "tv", "Home"),
            RemoteButtonEntity("b2", "r1", 1, "Amp power", "amp", "POST /power", 96f, 48f, "triangle", 135, "cyan", "g1", "Power"),
        ))
        db.activities().upsertActivity(ActivityEntity("a1", "Watch TV"))
        db.activities().upsertSteps(listOf(
            ActivityStepEntity("s1", "a1", 0, "amp", "Power", "POST /power", 500),
            ActivityStepEntity("s2", "a1", 1, "tv", "Home", "Home"),
        ))
    }

    @Test fun configurationSurvivesRestart() = runTest {
        seedUserData()
        db.close()
        db = open() // simulates the app process being restarted
        assertEquals(2, db.devices().all().size)
        assertEquals(tv, store.get("tv"))
        assertEquals(2, db.remotes().allButtons().size)
        assertEquals(2, db.activities().steps("a1").size)
    }

    @Test fun deletingADeviceKeepsUnrelatedConfiguration() = runTest {
        seedUserData()
        CredentialStore(db.credentials()).put("tv-net", "secret-token")
        db.devices().delete("tv")

        assertNull(db.devices().get("tv"))
        assertNull(db.credentials().get("tv-net"))
        // The other device and its own commands are untouched.
        assertNotNull(db.devices().get("amp"))
        assertEquals(1, db.devices().allCommands().size)
        // Remote and activity still exist; only the reference to the deleted device is cleared.
        assertEquals(listOf("r1"), db.remotes().allLayouts().map { it.id })
        assertEquals(null, db.remotes().allLayouts().single().deviceId)
        assertEquals(listOf(null, "amp"), db.remotes().allButtons().sortedBy { it.position }.map { it.deviceId })
        assertEquals(listOf("amp", null), db.activities().steps("a1").map { it.deviceId })
    }

    @Test fun upsertDoesNotCascade() = runTest {
        seedUserData()
        store.save(amp.copy(name = "Receiver"))
        assertEquals("Receiver", store.get("amp")!!.name)
        assertEquals(1, db.devices().allCommands().size)
        assertEquals("amp", db.activities().steps("a1").first().deviceId)
    }

    @Test fun removingAConnectionKeepsTheDevice() = runTest {
        seedUserData()
        val credentials = CredentialStore(db.credentials())
        credentials.put("tv-net", "secret-token")
        store.save(tv.copy(connections = tv.connections.filter { it.id == "tv-ir" }, preferredConnectionId = "tv-ir"))
        assertEquals(listOf("tv-ir"), store.get("tv")!!.connections.map { it.id })
        assertNull(credentials.get("tv-net"))
        assertEquals("tv", db.remotes().allLayouts().single().deviceId)
    }

    /** An app update moves the settings of version 1 into connections. Nothing may be lost, not even a saved password. */
    @Test fun databaseVersion1IsMigrated() = runTest {
        // Encrypted the way version 1 did, with the device's id.
        store.save(amp)
        CredentialStore(db.credentials()).put("amp", "Bearer abc123")
        val secret = db.credentials().get("amp")!!
        db.close()
        context.deleteDatabase(dbName)

        MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java).createDatabase(dbName, 1).use { old ->
            old.execSQL("INSERT INTO devices (id, name, categoryId, protocolId, manufacturerId, modelId, host, port, useTls, favorite, createdAtEpochMillis) " +
                "VALUES ('amp', 'Amp', 'audio', 'generic-http', 'generic', 'custom-http', '192.168.1.30', 80, 1, 1, 2)")
            old.execSQL("INSERT INTO device_commands (id, deviceId, label, payload) VALUES ('c1', 'amp', 'Power', 'POST /power')")
            old.execSQL("INSERT INTO remote_layouts (id, name, deviceId, columns, favorite) VALUES ('r1', 'Movie night', 'amp', 3, 0)")
            old.execSQL("INSERT INTO credentials (deviceId, iv, ciphertext) VALUES ('amp', ?, ?)", arrayOf<Any>(secret.iv, secret.ciphertext))
        }
        db = Room.databaseBuilder(context, AppDatabase::class.java, dbName).addMigrations(*AppDatabase.MIGRATIONS).build()

        val expected = Device("amp", "Amp", "audio", "generic", "custom-http", favorite = true, createdAtEpochMillis = 2)
            .with(SavedConnection("amp", "generic-http", "192.168.1.30", 80, useTls = true))
        assertEquals(expected, store.get("amp"))
        assertEquals("Bearer abc123", CredentialStore(db.credentials()).get("amp"))
        assertEquals("generic-http", db.devices().commands("amp").single().protocolId)
        assertEquals("amp", db.remotes().allLayouts().single().deviceId)
        // The references still work: deleting the device takes only what belongs to it.
        db.devices().delete("amp")
        assertNull(db.credentials().get("amp"))
        assertNull(db.remotes().allLayouts().single().deviceId)
    }

    /** Buttons made before they could be moved freely are kept, and wait for the screen to arrange them. */
    @Test fun databaseVersion2IsMigrated() = runTest {
        db.close()
        context.deleteDatabase(dbName)
        MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java).createDatabase(dbName, 2).use { old ->
            old.execSQL("INSERT INTO remote_layouts (id, name, columns, favorite) VALUES ('r1', 'Movie night', 2, 0)")
            old.execSQL("INSERT INTO remote_buttons (id, layoutId, position, label, commandPayload) VALUES ('b1', 'r1', 0, 'Home', 'Home')")
        }
        db = Room.databaseBuilder(context, AppDatabase::class.java, dbName).addMigrations(*AppDatabase.MIGRATIONS).build()
        assertEquals(RemoteButtonEntity("b1", "r1", 0, "Home", null, "Home"), db.remotes().allButtons().single())
        assertEquals(2, db.remotes().allLayouts().single().columns)
    }

    @Test fun bundledCatalogLoadsWithoutNetwork() = runTest {
        val prefs = AppPreferences(context)
        prefs.setInstalledCatalogVersion(-1)
        val catalog = CatalogRepository(context, db, prefs)
        catalog.ensureSeeded()
        assertTrue(catalog.manufacturers.first().any { it.id == "roku" })
        assertTrue(catalog.protocolDefinitions().any { p -> p.discovery.any { it.value == "roku:ecp" } })
        assertTrue(catalog.commands(tv, tv.connections.last()).any { it.id == "vol-up" })
    }

    @Test fun credentialsAreEncryptedAtRest() = runTest {
        store.save(amp)
        val store = CredentialStore(db.credentials())
        store.put("amp", "Bearer abc123")
        val raw = db.credentials().get("amp")!!
        assertFalse(String(raw.ciphertext, Charsets.ISO_8859_1).contains("abc123"))
        assertEquals("Bearer abc123", store.get("amp"))
    }

    @Test fun exportAndImportRoundTrip() = runTest {
        seedUserData()
        val credentials = CredentialStore(db.credentials())
        credentials.put("amp", "Bearer abc123")
        val manager = BackupManager(db, AppPreferences(context), credentials, context.contentResolver)
        val plain = BackupCodec.encode(manager.buildDocument())
        assertFalse(plain.contains("abc123"))

        val document = BackupCodec.decode(BackupCodec.encode(manager.buildDocument("backup-password".toCharArray())))
        val buttons = db.remotes().allButtons()
        db.clearAllTables()
        val summary = manager.import(document, "backup-password".toCharArray())
        assertEquals(2, summary.devices)
        assertEquals(1, summary.credentials)
        assertEquals("Bearer abc123", credentials.get("amp"))
        assertEquals(tv, store.get("tv")!!.copy(createdAtEpochMillis = 1))
        assertEquals(buttons, db.remotes().allButtons())
        assertEquals(2, db.activities().steps("a1").size)
    }
}
