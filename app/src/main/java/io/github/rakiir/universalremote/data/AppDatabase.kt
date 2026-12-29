package io.github.rakiir.universalremote.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The single on-device database. It is created automatically on first launch;
 * no setup, account or server is involved. Schema history is exported to
 * app/schemas so future migrations can be tested.
 */
@Database(
    entities = [
        DeviceEntity::class, DeviceConnectionEntity::class, DeviceIdentifierEntity::class, DeviceCommandEntity::class,
        RemoteLayoutEntity::class, RemoteButtonEntity::class,
        ActivityEntity::class, ActivityStepEntity::class,
        CredentialEntity::class,
        CatalogProtocolEntity::class, CatalogCategoryEntity::class, CatalogManufacturerEntity::class,
        CatalogModelEntity::class, CatalogCommandEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun devices(): DeviceDao
    abstract fun remotes(): RemoteDao
    abstract fun activities(): ActivityDao
    abstract fun credentials(): CredentialDao
    abstract fun catalog(): CatalogDao

    companion object {
        const val NAME = "universal-remote.db"

        /**
         * Moves how a device is reached out of the device itself. Each device gets one
         * connection with the same id, because the id is part of what authenticates
         * its encrypted credential. Room switches foreign keys on only after
         * migrating, so replacing a table does not touch the rows that refer to it.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) = listOf(
                "CREATE TABLE `device_connections` (`id` TEXT NOT NULL, `deviceId` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                    "`protocolId` TEXT NOT NULL, `host` TEXT, `port` INTEGER, `useTls` INTEGER NOT NULL, `commandSetId` TEXT, " +
                    "`irProfileId` TEXT, `confirmedAtEpochMillis` INTEGER, `descriptionLocation` TEXT, `discoveredName` TEXT, " +
                    "`discoveredModel` TEXT, `lastSeenAtEpochMillis` INTEGER, PRIMARY KEY(`id`), " +
                    "FOREIGN KEY(`deviceId`) REFERENCES `devices`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                "INSERT INTO `device_connections` (`id`, `deviceId`, `position`, `protocolId`, `host`, `port`, `useTls`, " +
                    "`discoveredName`, `discoveredModel`, `lastSeenAtEpochMillis`) " +
                    "SELECT `id`, `id`, 0, `protocolId`, `host`, `port`, `useTls`, `discoveredName`, `discoveredModel`, `lastSeenAtEpochMillis` FROM `devices`",
                "CREATE INDEX `index_device_connections_deviceId` ON `device_connections` (`deviceId`)",
                "CREATE TABLE `device_identifiers` (`deviceId` TEXT NOT NULL, `kind` TEXT NOT NULL, `value` TEXT NOT NULL, " +
                    "PRIMARY KEY(`deviceId`, `kind`, `value`), " +
                    "FOREIGN KEY(`deviceId`) REFERENCES `devices`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                "CREATE TABLE `devices_new` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `categoryId` TEXT NOT NULL, `manufacturerId` TEXT, " +
                    "`modelId` TEXT, `familyId` TEXT, `modelNumber` TEXT, `favorite` INTEGER NOT NULL, `preferredConnectionId` TEXT, " +
                    "`createdAtEpochMillis` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                "INSERT INTO `devices_new` (`id`, `name`, `categoryId`, `manufacturerId`, `modelId`, `favorite`, `preferredConnectionId`, `createdAtEpochMillis`) " +
                    "SELECT `id`, `name`, `categoryId`, `manufacturerId`, `modelId`, `favorite`, `id`, `createdAtEpochMillis` FROM `devices`",
                "DROP TABLE `devices`",
                "ALTER TABLE `devices_new` RENAME TO `devices`",
                "CREATE TABLE `credentials_new` (`connectionId` TEXT NOT NULL, `iv` BLOB NOT NULL, `ciphertext` BLOB NOT NULL, PRIMARY KEY(`connectionId`), " +
                    "FOREIGN KEY(`connectionId`) REFERENCES `device_connections`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                "INSERT INTO `credentials_new` SELECT `deviceId`, `iv`, `ciphertext` FROM `credentials`",
                "DROP TABLE `credentials`",
                "ALTER TABLE `credentials_new` RENAME TO `credentials`",
                "ALTER TABLE `device_commands` ADD COLUMN `protocolId` TEXT",
                "UPDATE `device_commands` SET `protocolId` = (SELECT `protocolId` FROM `device_connections` WHERE `id` = `device_commands`.`deviceId`)",
            ).forEach(db::execSQL)
        }

        /**
         * Buttons get a place, a shape and a color. Existing buttons have no place yet: how
         * large they are depends on their text, so the screen arranges them when it first shows them.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) = listOf(
                "`x` REAL", "`y` REAL", "`shape` TEXT NOT NULL DEFAULT 'pill'", "`rotation` INTEGER NOT NULL DEFAULT 0",
                "`color` TEXT NOT NULL DEFAULT 'default'", "`groupId` TEXT", "`commandName` TEXT",
            ).forEach { db.execSQL("ALTER TABLE `remote_buttons` ADD COLUMN $it") }
        }

        val MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3)

        fun create(context: Context, inMemory: Boolean = false): AppDatabase {
            val builder = if (inMemory) {
                Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            } else {
                Room.databaseBuilder(context, AppDatabase::class.java, NAME)
            }
            // Room enables SQLite foreign keys because the entities declare them,
            // so the ON DELETE rules in Entities.kt are enforced.
            return builder.addMigrations(*MIGRATIONS).build()
        }
    }
}
