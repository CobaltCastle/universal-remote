package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.core.backup.ActivityBackup
import io.github.rakiir.universalremote.core.backup.ActivityStepBackup
import io.github.rakiir.universalremote.core.backup.BackupCodec
import io.github.rakiir.universalremote.core.backup.BackupDocument
import io.github.rakiir.universalremote.core.backup.BackupFormatException
import io.github.rakiir.universalremote.core.backup.CommandBackup
import io.github.rakiir.universalremote.core.backup.ConnectionBackup
import io.github.rakiir.universalremote.core.backup.DeviceBackup
import io.github.rakiir.universalremote.core.backup.IdentifierBackup
import io.github.rakiir.universalremote.core.backup.PasswordCrypto
import io.github.rakiir.universalremote.core.backup.RemoteButtonBackup
import io.github.rakiir.universalremote.core.backup.RemoteLayoutBackup
import io.github.rakiir.universalremote.core.backup.WrongPasswordException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCodecTest {
    private val document = BackupDocument(
        createdAtEpochMillis = 1_700_000_000_000,
        appVersion = "1.0.0",
        devices = listOf(
            DeviceBackup("d1", "Living room", "streaming", "roku", "roku-player", favorite = true,
                connections = listOf(
                    ConnectionBackup("n1", "roku-ecp", "192.168.1.20", 8060, discoveredName = "Roku"),
                    ConnectionBackup("i1", "infrared", commandSetId = "ir-roku-tv", irProfileId = "roku-tv", confirmedAtEpochMillis = 7),
                ),
                preferredConnectionId = "i1", identifiers = listOf(IdentifierBackup("SERIAL_NUMBER", "x0001"))),
            DeviceBackup("d2", "Amp", "audio", connections = listOf(ConnectionBackup("d2", "generic-http", "amp.local", 80)),
                preferredConnectionId = "d2", commands = listOf(CommandBackup("c1", "Power", "POST /power", "generic-http"))),
        ),
        remotes = listOf(RemoteLayoutBackup("r1", "Movie night", null, 3, false,
            listOf(
                RemoteButtonBackup("b1", 0, "Home", "d1", "Home"),
                RemoteButtonBackup("b2", 1, "+", "d1", "VolumeUp", 96f, 48.5f, "triangle", 45, "purple", "g1", "Volume +"),
            ))),
        activities = listOf(ActivityBackup("a1", "Watch TV", true,
            listOf(ActivityStepBackup("s1", 0, "d2", "Power", "POST /power", 500)))),
        preferences = mapOf("theme" to "dark"),
    )

    @Test fun roundTripPreservesEverything() {
        val text = BackupCodec.encode(document)
        assertTrue(text.contains("\"formatVersion\": 2"))
        assertEquals(document, BackupCodec.decode(text))
    }

    /** Files written before devices could have several connections. */
    @Test fun version1BackupsAreUpgraded() {
        val old = """
            {"format":"universal-remote-backup","formatVersion":1,"createdAtEpochMillis":1,"appVersion":"1.0.0",
             "devices":[{"id":"d2","name":"Amp","categoryId":"audio","protocolId":"generic-http","host":"amp.local","port":80,
               "useTls":true,"favorite":true,"commands":[{"id":"c1","label":"Power","payload":"POST /power"}]}]}
        """.trimIndent()
        val device = BackupCodec.decode(old).devices.single()
        assertEquals(
            DeviceBackup("d2", "Amp", "audio", favorite = true,
                connections = listOf(ConnectionBackup("d2", "generic-http", "amp.local", 80, useTls = true)),
                preferredConnectionId = "d2", commands = listOf(CommandBackup("c1", "Power", "POST /power", "generic-http"))),
            device,
        )
    }

    @Test(expected = BackupFormatException::class)
    fun damagedVersion1BackupsAreRejected() {
        BackupCodec.decode("""{"format":"universal-remote-backup","formatVersion":1,"createdAtEpochMillis":1,"appVersion":"1","devices":[{"id":"x"}]}""")
    }

    @Test fun credentialsAreNeverPlaintext() {
        val secret = "hunter2-very-secret"
        val withCreds = document.copy(
            encryptedCredentials = BackupCodec.encryptCredentials(mapOf("d2" to secret), "correct horse".toCharArray()),
        )
        val text = BackupCodec.encode(withCreds)
        assertFalse(text.contains(secret))
        val decoded = BackupCodec.decode(text)
        assertEquals(mapOf("d2" to secret),
            BackupCodec.decryptCredentials(decoded.encryptedCredentials!!, "correct horse".toCharArray()))
    }

    @Test(expected = WrongPasswordException::class)
    fun wrongPasswordIsDetected() {
        val payload = PasswordCrypto.encrypt("x".toByteArray(), "password-one".toCharArray(), iterations = 10_000)
        PasswordCrypto.decrypt(payload, "password-two".toCharArray())
    }

    @Test(expected = BackupFormatException::class)
    fun newerFormatIsRejectedClearly() {
        BackupCodec.decode("""{"format":"universal-remote-backup","formatVersion":99,"createdAtEpochMillis":0,"appVersion":"9"}""")
    }

    @Test(expected = BackupFormatException::class)
    fun unrelatedJsonIsRejected() {
        BackupCodec.decode("""{"hello":"world"}""")
    }
}
