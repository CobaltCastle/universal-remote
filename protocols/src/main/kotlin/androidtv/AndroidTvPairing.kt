package io.github.rakiir.universalremote.protocols.androidtv

import io.github.rakiir.universalremote.core.net.ClientIdentity
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalSocket
import io.github.rakiir.universalremote.core.net.MessageConnection
import io.github.rakiir.universalremote.core.net.PinnedTrust
import io.github.rakiir.universalremote.protocols.common.PairingResult
import io.github.rakiir.universalremote.protocols.common.REMOTE_NAME
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.common.TvRefusedException
import io.github.rakiir.universalremote.protocols.common.pairing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigInteger
import java.net.InetAddress
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey

/**
 * Google's TV pairing protocol on port 6467. The TV shows a six-character code;
 * sending a hash over that code and both certificates proves that the owner sees
 * the screen and that nobody sits in between.
 */
internal class AndroidTvPairing(private val pairingPort: Int, private val remotePort: Int) {

    suspend fun start(address: InetAddress): PairingResult = withContext(Dispatchers.IO) {
        val identity = ClientIdentity.generate()
        val trust = PinnedTrust(null, identity)
        val connection = MessageConnection(LocalSocket.open(LocalEndpoint(address, pairingPort, useTls = true), trust), ProtoMessage::read)
        try {
            connection.exchange(PAIRING_REQUEST, PAIRING_REQUEST_ACK) { string(1, "atvremote"); string(2, REMOTE_NAME) }
            connection.exchange(OPTIONS, OPTIONS) { message(1) { hexCode() }; int(3, ROLE_INPUT) }
            connection.exchange(CONFIGURATION, CONFIGURATION_ACK) { message(1) { hexCode() }; int(2, ROLE_INPUT) }
            Challenge(address, identity, trust, connection)
        } catch (e: Throwable) {
            connection.close()
            throw e
        }
    }

    private inner class Challenge(
        private val address: InetAddress,
        private val identity: ClientIdentity,
        private val trust: PinnedTrust,
        private val connection: MessageConnection<ProtoMessage>,
    ) : PairingResult.PinRequired() {
        override suspend fun finish(pin: String): PairingResult = pairing {
            val code = pin.trim().uppercase()
            require(CODE.matches(code)) { "Enter the six letters and digits shown on the TV" }
            val server = trust.seenPublicKey as? RSAPublicKey ?: throw TvRefusedException("This TV uses an unsupported certificate")
            val secret = secret(identity.publicKey, server, code)
            // The first two characters are a checksum over the others.
            require(secret[0] == code.take(2).toInt(16).toByte()) { "That code does not match. Check it and try again." }
            withContext(Dispatchers.IO) { connection.exchange(SECRET, SECRET_ACK) { bytes(1, secret) } }
            connection.close()

            // The control port may use another certificate, so record that one now that the TV is known to be genuine.
            val endpoint = LocalEndpoint(address, remotePort, useTls = true)
            val controlTrust = PinnedTrust(null, identity)
            AndroidTvDevice.connect(endpoint, controlTrust).close()
            PairingResult.Paired(endpoint, TvCredential(identity.encode(), controlTrust.seenPin))
        }

        override suspend fun cancel() = connection.close()
    }

    private suspend fun MessageConnection<ProtoMessage>.exchange(field: Int, answer: Int, build: ProtoWriter.() -> Unit) {
        write(ProtoWriter().int(1, PROTOCOL_VERSION).int(2, STATUS_OK).message(field, build).framed())
        val reply = receive(REPLY_TIMEOUT_MILLIS)
        if (reply.int(2) != STATUS_OK || !reply.has(answer)) throw TvRefusedException("The TV declined the request")
    }

    private fun ProtoWriter.hexCode() { int(1, ENCODING_HEXADECIMAL); int(2, CODE_LENGTH) }

    internal companion object {
        const val DEFAULT_PORT = 6467
        private const val PROTOCOL_VERSION = 2
        const val STATUS_OK = 200
        const val PAIRING_REQUEST = 10
        const val PAIRING_REQUEST_ACK = 11
        const val OPTIONS = 20
        const val CONFIGURATION = 30
        const val CONFIGURATION_ACK = 31
        const val SECRET = 40
        const val SECRET_ACK = 41
        private const val ENCODING_HEXADECIMAL = 3
        private const val CODE_LENGTH = 6
        private const val ROLE_INPUT = 1
        private const val REPLY_TIMEOUT_MILLIS = 10_000L
        private val CODE = Regex("^[0-9A-F]{6}$")

        fun secret(client: RSAPublicKey, server: RSAPublicKey, code: String): ByteArray =
            MessageDigest.getInstance("SHA-256").run {
                for (key in listOf(client, server)) {
                    update(key.modulus.unsignedBytes())
                    update(key.publicExponent.unsignedBytes())
                }
                update(code.drop(2).chunked(2).map { it.toInt(16).toByte() }.toByteArray())
                digest()
            }

        private fun BigInteger.unsignedBytes(): ByteArray = toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
    }
}
