package io.github.rakiir.universalremote.core.net

import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

class ChangedCertificateException : CertificateException("The device presented a different certificate than when it was paired")

/**
 * Trust on first use for TVs, which use self-signed certificates that no CA can
 * vouch for. While pairing ([expectedPin] is null) the certificate is accepted
 * and its public-key hash is recorded in [seenPin]. That hash is stored with the
 * pairing, and from then on only the same key is accepted, so another machine on
 * the network cannot impersonate the TV and collect its access token.
 *
 * Only ever used for connections to addresses that pass [LocalNetworkPolicy].
 */
class PinnedTrust(
    private val expectedPin: String?,
    /** Presented to TVs that recognise a paired phone by its certificate. */
    private val identity: ClientIdentity? = null,
) : X509TrustManager {
    @Volatile var seenPin: String? = null
        private set
    @Volatile var seenPublicKey: PublicKey? = null
        private set

    val socketFactory: SSLSocketFactory by lazy {
        SSLContext.getInstance("TLS").apply { init(identity?.let { arrayOf(it) }, arrayOf(this@PinnedTrust), null) }.socketFactory
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate")
        val pin = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(leaf.publicKey.encoded))
        if (expectedPin != null && pin != expectedPin) throw ChangedCertificateException()
        seenPin = pin
        seenPublicKey = leaf.publicKey
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("Client certificates are not used")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
