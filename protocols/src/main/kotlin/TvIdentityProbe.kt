package io.github.rakiir.universalremote.protocols

import io.github.rakiir.universalremote.core.IdentityProbe
import io.github.rakiir.universalremote.core.discovery.DescriptionLocation
import io.github.rakiir.universalremote.core.discovery.UpnpDescriptionParser
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.core.net.PinnedTrust
import io.github.rakiir.universalremote.models.DeviceIdentifier
import io.github.rakiir.universalremote.models.DeviceIdentity
import io.github.rakiir.universalremote.models.IdentifierKind
import io.github.rakiir.universalremote.protocols.common.div
import io.github.rakiir.universalremote.protocols.common.items
import io.github.rakiir.universalremote.protocols.common.parseObject
import io.github.rakiir.universalremote.protocols.common.text
import io.github.rakiir.universalremote.protocols.samsung.SamsungDevice
import kotlinx.serialization.json.JsonElement
import java.io.IOException

/**
 * Asks TVs who they are, with the requests each protocol answers before pairing.
 * No credential is ever sent, because the answer decides whether the device may
 * have it. Where a protocol has no such request, the UPnP description the TV
 * was found with is read again.
 */
class TvIdentityProbe(
    // Short, because this runs before the first command after a while.
    private val http: LocalHttpClient = LocalHttpClient(connectTimeoutMillis = 1_000, readTimeoutMillis = 2_000),
    private val samsungInfoPort: Int = SamsungDevice.PLAIN_PORT,
) : IdentityProbe {
    override suspend fun identify(protocolId: String, endpoint: LocalEndpoint, descriptionLocation: String?): DeviceIdentity? {
        val own = when (protocolId) {
            Protocols.ROKU_ECP -> roku(endpoint)
            Protocols.SAMSUNG_TIZEN -> samsung(endpoint)
            Protocols.VIZIO_SMARTCAST -> smartCast(endpoint)
            Protocols.SONY_BRAVIA -> bravia(endpoint)
            else -> null
        }
        if (own != null && own.identifiers.isNotEmpty()) return own
        val description = DescriptionLocation.parse(descriptionLocation)?.let { UpnpDescriptionParser.fetch(http, endpoint.address, it) } ?: return own
        return DeviceIdentity(
            description.identifiers, own?.name ?: description.friendlyName, own?.manufacturer ?: description.manufacturer, own?.model ?: description.model,
        )
    }

    private suspend fun roku(endpoint: LocalEndpoint): DeviceIdentity? {
        val xml = get(endpoint, "/query/device-info") ?: return null
        fun tag(name: String) = Regex("<$name>\\s*([^<]{1,100}?)\\s*</$name>").find(xml)?.groupValues?.get(1)
        return identity(
            serial = tag("serial-number"), id = tag("device-id"), macs = listOf(tag("wifi-mac"), tag("ethernet-mac")),
            name = tag("user-device-name") ?: tag("friendly-device-name"), manufacturer = tag("vendor-name"), model = tag("friendly-model-name") ?: tag("model-name"),
        )
    }

    private suspend fun samsung(endpoint: LocalEndpoint): DeviceIdentity? {
        val reply = get(LocalEndpoint(endpoint.address, samsungInfoPort), "/api/v2/")?.let(::parseObject) ?: return null
        val device = reply / "device"
        return identity(
            id = ((device / "duid").text ?: (device / "id").text)?.removePrefix("uuid:"), macs = listOf((device / "wifiMac").text),
            name = (device / "name").text, manufacturer = "Samsung", model = (device / "modelName").text,
        )
    }

    private suspend fun smartCast(endpoint: LocalEndpoint): DeviceIdentity? {
        val reply = get(endpoint, "/state/device/deviceinfo")?.let(::parseObject) ?: return null
        val info = (reply / "items").items.firstOrNull() / "value"
        return identity(
            serial = (info / "system_info" / "serial_number").text, name = (info / "cast_name").text,
            manufacturer = "Vizio", model = (info / "model_name").text ?: (info / "system_info" / "model_name").text,
        )
    }

    /** Only the model: Sony gives the serial number to paired apps alone. */
    private suspend fun bravia(endpoint: LocalEndpoint): DeviceIdentity? {
        val body = """{"method":"getInterfaceInformation","id":1,"params":[],"version":"1.0"}"""
        val info: JsonElement = request(endpoint, "POST", "/sony/system", body)?.let(::parseObject)?.let { it / "result" }.items.firstOrNull() ?: return null
        return DeviceIdentity(manufacturer = "Sony", model = (info / "modelName").text)
    }

    private fun identity(
        serial: String? = null, id: String? = null, macs: List<String?> = emptyList(), name: String?, manufacturer: String?, model: String?,
    ) = DeviceIdentity(
        setOfNotNull(DeviceIdentifier.of(IdentifierKind.SERIAL_NUMBER, serial), DeviceIdentifier.of(IdentifierKind.MANUFACTURER_ID, id)) +
            macs.mapNotNull { DeviceIdentifier.of(IdentifierKind.MAC, it) },
        name?.takeIf { it.isNotBlank() }, manufacturer?.takeIf { it.isNotBlank() }, model?.takeIf { it.isNotBlank() },
    )

    private suspend fun get(endpoint: LocalEndpoint, path: String) = request(endpoint, "GET", path)

    private suspend fun request(endpoint: LocalEndpoint, method: String, path: String, body: String? = null): String? = try {
        // Nothing secret is sent, so any certificate will do. The pinned one is checked when the TV is actually used.
        http.request(endpoint, method, path, body, trust = if (endpoint.useTls) PinnedTrust(null) else null).takeIf { it.isSuccess }?.body
    } catch (_: IOException) {
        null
    }
}
