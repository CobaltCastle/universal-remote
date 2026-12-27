package io.github.rakiir.universalremote.protocols

import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.protocols.androidtv.AndroidTvDevice
import io.github.rakiir.universalremote.protocols.androidtv.AndroidTvPairing
import io.github.rakiir.universalremote.protocols.bravia.BraviaDevice
import io.github.rakiir.universalremote.protocols.bravia.BraviaPairing
import io.github.rakiir.universalremote.protocols.common.PairingResult
import io.github.rakiir.universalremote.protocols.common.pairing
import io.github.rakiir.universalremote.protocols.samsung.SamsungDevice
import io.github.rakiir.universalremote.protocols.samsung.SamsungPairing
import io.github.rakiir.universalremote.protocols.smartcast.SmartCastDevice
import io.github.rakiir.universalremote.protocols.smartcast.SmartCastPairing
import io.github.rakiir.universalremote.protocols.vidaa.VidaaDevice
import io.github.rakiir.universalremote.protocols.vidaa.VidaaPairing
import io.github.rakiir.universalremote.protocols.webos.WebOsDevice
import io.github.rakiir.universalremote.protocols.webos.WebOsPairing
import java.net.InetAddress

/** Ports each brand listens on. Only replaced in tests. */
data class TvPorts(
    val samsungTls: Int = SamsungDevice.TLS_PORT,
    val samsungPlain: Int = SamsungDevice.PLAIN_PORT,
    val webOsTls: Int = WebOsDevice.TLS_PORT,
    val webOsPlain: Int = WebOsDevice.PLAIN_PORT,
    val bravia: Int = BraviaDevice.DEFAULT_PORT,
    val smartCast: List<Int> = listOf(SmartCastDevice.DEFAULT_PORT, SmartCastDevice.OLD_PORT),
    val androidTv: Int = AndroidTvDevice.DEFAULT_PORT,
    val androidTvPairing: Int = AndroidTvPairing.DEFAULT_PORT,
    val vidaa: Int = VidaaDevice.DEFAULT_PORT,
)

/** Pairs this phone with a TV, directly over the local network. No account or cloud service is involved. */
class TvPairing(
    private val http: LocalHttpClient = LocalHttpClient(),
    private val ports: TvPorts = TvPorts(),
    private val approvalTimeoutMillis: Long = 90_000,
) {
    /** Starts pairing. [key] is only used for `PairingMethod.KEY_FROM_TV_SETTINGS`. */
    suspend fun start(protocolId: String, address: InetAddress, key: String? = null): PairingResult = pairing {
        when (protocolId) {
            Protocols.SAMSUNG_TIZEN ->
                SamsungPairing(http, ports.samsungTls, ports.samsungPlain, approvalTimeoutMillis).pair(address)
            Protocols.LG_WEBOS -> WebOsPairing(ports.webOsTls, ports.webOsPlain, approvalTimeoutMillis).pair(address)
            Protocols.SONY_BRAVIA -> BraviaPairing(http, ports.bravia).pair(address, key?.trim().orEmpty())
            Protocols.VIZIO_SMARTCAST -> SmartCastPairing(http, ports.smartCast).start(address)
            Protocols.ANDROID_TV -> AndroidTvPairing(ports.androidTvPairing, ports.androidTv).start(address)
            Protocols.HISENSE_VIDAA -> VidaaPairing(ports.vidaa).start(address)
            else -> throw UnsupportedProtocolException(protocolId)
        }
    }
}
