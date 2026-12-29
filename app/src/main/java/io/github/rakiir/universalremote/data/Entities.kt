package io.github.rakiir.universalremote.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.rakiir.universalremote.models.layout.ButtonColor
import io.github.rakiir.universalremote.models.layout.ButtonShape

// ---- User configuration -------------------------------------------------
// Ids are random UUID strings so backups from several phones can be merged.
// A device is one physical TV or appliance. How to reach it is kept apart, in
// device_connections, and each connection has its own credential.
// Foreign keys are chosen so that deleting a device only removes what belongs
// to it (its connections with their credentials, its own commands), and
// deleting a connection leaves the device alone. Remotes and activities that merely
// reference the device keep existing; the reference becomes null and the UI
// shows the button or step as "device missing".

@Entity(tableName = "devices")
data class DeviceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val categoryId: String,
    val manufacturerId: String? = null,
    val modelId: String? = null,
    val familyId: String? = null,
    val modelNumber: String? = null,
    val favorite: Boolean = false,
    val preferredConnectionId: String? = null,
    val createdAtEpochMillis: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "device_connections",
    foreignKeys = [ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("deviceId")],
)
data class DeviceConnectionEntity(
    @PrimaryKey val id: String,
    val deviceId: String,
    val position: Int,
    val protocolId: String,
    val host: String? = null,
    val port: Int? = null,
    val useTls: Boolean = false,
    val commandSetId: String? = null,
    val irProfileId: String? = null,
    val confirmedAtEpochMillis: Long? = null,
    /** Locally cached metadata from discovery; never sent anywhere. */
    val descriptionLocation: String? = null,
    val discoveredName: String? = null,
    val discoveredModel: String? = null,
    val lastSeenAtEpochMillis: Long? = null,
)

/** What a physical device is recognised by, such as its serial number. Never sent anywhere. */
@Entity(
    tableName = "device_identifiers",
    primaryKeys = ["deviceId", "kind", "value"],
    foreignKeys = [ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.CASCADE)],
)
data class DeviceIdentifierEntity(val deviceId: String, val kind: String, val value: String)

@Entity(
    tableName = "device_commands",
    foreignKeys = [ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("deviceId")],
)
data class DeviceCommandEntity(
    @PrimaryKey val id: String,
    val deviceId: String,
    val label: String,
    val payload: String,
    /** The protocol [payload] is written for, because a device can have connections of several. */
    val protocolId: String? = null,
)

@Entity(
    tableName = "remote_layouts",
    foreignKeys = [ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.SET_NULL)],
    indices = [Index("deviceId")],
)
data class RemoteLayoutEntity(
    @PrimaryKey val id: String,
    val name: String,
    val deviceId: String? = null,
    /** Only used to arrange buttons that have no place yet, from before they could be moved freely. */
    val columns: Int = 3,
    val favorite: Boolean = false,
)

@Entity(
    tableName = "remote_buttons",
    foreignKeys = [
        ForeignKey(RemoteLayoutEntity::class, ["id"], ["layoutId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [Index("layoutId"), Index("deviceId")],
)
data class RemoteButtonEntity(
    @PrimaryKey val id: String,
    val layoutId: String,
    val position: Int,
    val label: String,
    val deviceId: String?,
    /** Empty for the caption of a button group, which does nothing. */
    val commandPayload: String,
    /** The center of the button on the canvas (see RemoteCanvas), or null if it was not placed yet. */
    val x: Float? = null,
    val y: Float? = null,
    /** Ids of ButtonShape and ButtonColor. */
    @ColumnInfo(defaultValue = "pill") val shape: String = ButtonShape.DEFAULT.id,
    @ColumnInfo(defaultValue = "0") val rotation: Int = 0,
    @ColumnInfo(defaultValue = "default") val color: String = ButtonColor.DEFAULT.id,
    /** Buttons of the same group are moved, recolored and deleted together. */
    val groupId: String? = null,
    /** What the button does, for when [label] is only a symbol or was changed. */
    val commandName: String? = null,
)

@Entity(tableName = "activities")
data class ActivityEntity(
    @PrimaryKey val id: String,
    val name: String,
    val favorite: Boolean = false,
)

@Entity(
    tableName = "activity_steps",
    foreignKeys = [
        ForeignKey(ActivityEntity::class, ["id"], ["activityId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(DeviceEntity::class, ["id"], ["deviceId"], onDelete = ForeignKey.SET_NULL),
    ],
    indices = [Index("activityId"), Index("deviceId")],
)
data class ActivityStepEntity(
    @PrimaryKey val id: String,
    val activityId: String,
    val position: Int,
    val deviceId: String?,
    val label: String,
    val commandPayload: String,
    val delayMillis: Long = 0,
)

/** The secret of one connection, encrypted with a non-exportable Android Keystore key. */
@Entity(
    tableName = "credentials",
    foreignKeys = [ForeignKey(DeviceConnectionEntity::class, ["id"], ["connectionId"], onDelete = ForeignKey.CASCADE)],
)
data class CredentialEntity(
    @PrimaryKey val connectionId: String,
    val iv: ByteArray,
    val ciphertext: ByteArray,
) {
    override fun equals(other: Any?) = other is CredentialEntity && other.connectionId == connectionId &&
        other.iv.contentEquals(iv) && other.ciphertext.contentEquals(ciphertext)
    override fun hashCode() = connectionId.hashCode()
}

// ---- Bundled catalog (rebuilt from assets/catalog/catalog.json) ----------
// No foreign keys point from user tables into these, so replacing the catalog
// on an app update can never delete user configuration.

@Entity(tableName = "catalog_protocols")
data class CatalogProtocolEntity(
    @PrimaryKey val id: String,
    val name: String,
    val transport: String,
    val defaultPort: Int?,
    val requiresCredentials: Boolean,
    val allowsCustomCommands: Boolean,
    val description: String,
)

@Entity(tableName = "catalog_categories")
data class CatalogCategoryEntity(@PrimaryKey val id: String, val name: String)

@Entity(tableName = "catalog_manufacturers")
data class CatalogManufacturerEntity(@PrimaryKey val id: String, val name: String)

@Entity(tableName = "catalog_models", primaryKeys = ["manufacturerId", "id"])
data class CatalogModelEntity(
    val manufacturerId: String,
    val id: String,
    val name: String,
    val categoryId: String,
    /** Comma-separated protocol ids. */
    val protocolIds: String,
    val commandSetId: String?,
    val capabilities: String,
    val notes: String?,
)

@Entity(tableName = "catalog_commands", primaryKeys = ["commandSetId", "id"])
data class CatalogCommandEntity(
    val commandSetId: String,
    val id: String,
    val position: Int,
    val label: String,
    val payload: String,
    val commandGroup: String?,
)
