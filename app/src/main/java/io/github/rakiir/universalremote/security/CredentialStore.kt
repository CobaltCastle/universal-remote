package io.github.rakiir.universalremote.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.rakiir.universalremote.core.DeviceCredentials
import io.github.rakiir.universalremote.data.CredentialDao
import io.github.rakiir.universalremote.data.CredentialEntity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Device credentials (tokens, passwords, Authorization values) are encrypted
 * with an AES-256-GCM key that lives in the Android Keystore and can never be
 * exported from it. Only ciphertext is stored in the database. Secrets are
 * never logged and never included in a backup unless the user explicitly
 * chooses an encrypted, password-protected export.
 */
class CredentialStore(private val dao: CredentialDao) : DeviceCredentials {

    override suspend fun put(connectionId: String, secret: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(connectionId.toByteArray())
        val ciphertext = cipher.doFinal(secret.toByteArray())
        dao.upsert(CredentialEntity(connectionId, cipher.iv, ciphertext))
    }

    override suspend fun get(connectionId: String): String? {
        val entity = dao.get(connectionId) ?: return null
        return decrypt(entity)
    }

    override suspend fun has(connectionId: String): Boolean = dao.get(connectionId) != null

    override suspend fun remove(connectionId: String) = dao.delete(connectionId)

    suspend fun all(): Map<String, String> = dao.all().mapNotNull { e -> decrypt(e)?.let { e.connectionId to it } }.toMap()

    private fun decrypt(entity: CredentialEntity): String? = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, entity.iv))
        cipher.updateAAD(entity.connectionId.toByteArray())
        String(cipher.doFinal(entity.ciphertext))
    }.getOrNull()

    @Synchronized
    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "device-credentials-v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
