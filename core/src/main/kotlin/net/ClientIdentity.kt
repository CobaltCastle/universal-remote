package io.github.rakiir.universalremote.core.net

import java.io.ByteArrayInputStream
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Principal
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/**
 * A key pair with a self-signed certificate that identifies this phone to one
 * TV. A new one is made for every pairing, so TVs cannot be used to link phones,
 * and the certificate contains nothing about the phone or its owner.
 */
class ClientIdentity private constructor(
    private val privateKey: PrivateKey,
    private val certificate: X509Certificate,
) : X509ExtendedKeyManager() {
    val publicKey: RSAPublicKey get() = certificate.publicKey as RSAPublicKey

    /** Contains the private key: store it as a credential. */
    fun encode(): String = listOf(privateKey.encoded, certificate.encoded).joinToString(".") { Base64.getEncoder().encodeToString(it) }

    // The certificate is always offered, even if the TV lists other issuers: it recognises the key, not a CA.
    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
    override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
    override fun getCertificateChain(alias: String?) = arrayOf(certificate)
    override fun getPrivateKey(alias: String?) = privateKey
    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null

    companion object {
        private const val ALIAS = "remote"

        /** Slow (creates an RSA key); do not call it on the main thread. */
        fun generate(): ClientIdentity {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            return ClientIdentity(pair.private, parse(SelfSignedCertificate.create(pair.private, pair.public)))
        }

        fun decode(text: String): ClientIdentity {
            val (key, certificate) = text.split('.').map { Base64.getDecoder().decode(it) }
            return ClientIdentity(KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key)), parse(certificate))
        }

        private fun parse(der: ByteArray) =
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    }
}

/** Writes a minimal X.509 certificate. The Android platform has no public API for this outside its keystore. */
private object SelfSignedCertificate {
    private val SHA256_WITH_RSA = sequence(tlv(0x06, bytes(0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x0b)), tlv(0x05))
    private val COMMON_NAME = tlv(0x06, bytes(0x55, 0x04, 0x03))
    private val BASIC_CONSTRAINTS = tlv(0x06, bytes(0x55, 0x1d, 0x13))

    fun create(privateKey: PrivateKey, publicKey: PublicKey): ByteArray {
        val name = sequence(tlv(0x31, sequence(COMMON_NAME, tlv(0x0c, "Universal Remote".toByteArray()))))
        // Fixed dates: the certificate does not reveal when it was made.
        val validity = sequence(tlv(0x17, "200101000000Z".toByteArray()), tlv(0x17, "491231235959Z".toByteArray()))
        val certificateAuthority = sequence(tlv(0x01, bytes(0xff)), tlv(0x02, bytes(0)))
        val extensions = tlv(0xa3, sequence(sequence(BASIC_CONSTRAINTS, tlv(0x04, certificateAuthority))))
        val version3 = tlv(0xa0, tlv(0x02, bytes(2)))
        val serial = tlv(0x02, bytes(1))
        val body = sequence(version3, serial, SHA256_WITH_RSA, name, validity, name, publicKey.encoded, extensions)
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(body)
            sign()
        }
        return sequence(body, SHA256_WITH_RSA, tlv(0x03, bytes(0) + signature))
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun sequence(vararg parts: ByteArray) = tlv(0x30, *parts)

    private fun tlv(tag: Int, vararg parts: ByteArray): ByteArray {
        val content = parts.fold(ByteArray(0)) { acc, part -> acc + part }
        val length = when {
            content.size < 0x80 -> bytes(content.size)
            content.size < 0x100 -> bytes(0x81, content.size)
            else -> bytes(0x82, content.size ushr 8, content.size and 0xff)
        }
        return bytes(tag) + length + content
    }
}
