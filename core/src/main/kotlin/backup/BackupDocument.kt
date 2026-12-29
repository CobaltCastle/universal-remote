package io.github.rakiir.universalremote.core.backup

import io.github.rakiir.universalremote.models.layout.ButtonColor
import io.github.rakiir.universalremote.models.layout.ButtonShape
import kotlinx.serialization.Serializable

/**
 * Portable, versioned JSON backup of everything the user configured.
 * See docs/BACKUP_FORMAT.md. Bump [BackupCodec.CURRENT_FORMAT_VERSION] and add
 * a migration in [BackupCodec] whenever this structure changes.
 */
@Serializable
data class BackupDocument(
    val format: String = BackupCodec.FORMAT_ID,
    val formatVersion: Int = BackupCodec.CURRENT_FORMAT_VERSION,
    val createdAtEpochMillis: Long,
    val appVersion: String,
    val devices: List<DeviceBackup> = emptyList(),
    val remotes: List<RemoteLayoutBackup> = emptyList(),
    val activities: List<ActivityBackup> = emptyList(),
    val preferences: Map<String, String> = emptyMap(),
    /** Present only when the user explicitly chose to include credentials and set a password. */
    val encryptedCredentials: EncryptedPayload? = null,
)

@Serializable
data class DeviceBackup(
    val id: String,
    val name: String,
    val categoryId: String,
    val manufacturerId: String? = null,
    val modelId: String? = null,
    val familyId: String? = null,
    val modelNumber: String? = null,
    val favorite: Boolean = false,
    val connections: List<ConnectionBackup> = emptyList(),
    val preferredConnectionId: String? = null,
    /** What the device is recognised by when it is found on the network again. */
    val identifiers: List<IdentifierBackup> = emptyList(),
    val commands: List<CommandBackup> = emptyList(),
)

@Serializable
data class ConnectionBackup(
    val id: String,
    val protocolId: String,
    val host: String? = null,
    val port: Int? = null,
    val useTls: Boolean = false,
    val commandSetId: String? = null,
    val irProfileId: String? = null,
    val confirmedAtEpochMillis: Long? = null,
    val descriptionLocation: String? = null,
    val discoveredName: String? = null,
    val discoveredModel: String? = null,
)

@Serializable
data class IdentifierBackup(val kind: String, val value: String)

@Serializable
data class CommandBackup(
    val id: String,
    val label: String,
    val payload: String,
    /** The protocol [payload] is written for. */
    val protocolId: String? = null,
)

@Serializable
data class RemoteLayoutBackup(
    val id: String,
    val name: String,
    val deviceId: String? = null,
    /** Only used to arrange buttons without a place, from before they could be moved freely. */
    val columns: Int = 3,
    val favorite: Boolean = false,
    val buttons: List<RemoteButtonBackup> = emptyList(),
)

@Serializable
data class RemoteButtonBackup(
    val id: String,
    val position: Int,
    val label: String,
    val deviceId: String?,
    val commandPayload: String,
    /** The center of the button, or null in backups from before buttons could be moved freely. */
    val x: Float? = null,
    val y: Float? = null,
    val shape: String = ButtonShape.DEFAULT.id,
    val rotation: Int = 0,
    val color: String = ButtonColor.DEFAULT.id,
    val groupId: String? = null,
    val commandName: String? = null,
)

@Serializable
data class ActivityBackup(
    val id: String,
    val name: String,
    val favorite: Boolean = false,
    val steps: List<ActivityStepBackup> = emptyList(),
)

@Serializable
data class ActivityStepBackup(
    val id: String,
    val position: Int,
    val deviceId: String?,
    val label: String,
    val commandPayload: String,
    val delayMillis: Long = 0,
)

/** Connection id to secret, encrypted with a key derived from the user's backup password. */
@Serializable
data class CredentialBundle(val credentials: Map<String, String>)

@Serializable
data class EncryptedPayload(
    val kdf: String,
    val iterations: Int,
    val salt: String,
    val cipher: String,
    val iv: String,
    val ciphertext: String,
)
