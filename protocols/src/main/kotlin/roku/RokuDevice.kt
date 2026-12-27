package io.github.rakiir.universalremote.protocols.roku

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.ConnectionResult
import io.github.rakiir.universalremote.core.RemoteDevice
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.protocols.common.TvRefusedException
import io.github.rakiir.universalremote.protocols.common.connecting
import io.github.rakiir.universalremote.protocols.common.safely
import java.net.URLEncoder

/**
 * Roku External Control Protocol: plain HTTP on port 8060 of the device,
 * discovered with SSDP search target `roku:ecp`. Payloads are ECP key names
 * (e.g. `Home`, `Select`, `VolumeUp`) or `Lit_<char>` for text entry.
 */
class RokuDevice(
    private val endpoint: LocalEndpoint,
    private val http: LocalHttpClient,
) : RemoteDevice {

    override suspend fun send(payload: String): CommandResult = safely {
        require(KEY.matches(payload)) { "Invalid Roku key '$payload'" }
        val key = URLEncoder.encode(payload, "UTF-8")
        val result = http.request(endpoint, "POST", "/keypress/$key")
        if (result.isSuccess) CommandResult.Success else CommandResult.Failure("Device answered HTTP ${result.status}")
    }

    override suspend fun connect(): ConnectionResult = connecting {
        val status = http.request(endpoint, "GET", "/query/device-info").status
        // Roku asks its owner in the settings whether apps may control it.
        if (status == 403) throw TvRefusedException("The Roku does not allow control by apps. Change this in Settings > System > Advanced system settings > Control by mobile apps.")
        if (status !in 200..299) throw TvRefusedException("Device answered HTTP $status")
    }

    companion object {
        const val DEFAULT_PORT = 8060
        private val KEY = Regex("""^(Lit_.{1,4}|[A-Za-z0-9]{1,32})$""")
    }
}
