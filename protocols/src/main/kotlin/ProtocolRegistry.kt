package io.github.rakiir.universalremote.protocols

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.ConnectionResult
import io.github.rakiir.universalremote.core.DeviceConnection
import io.github.rakiir.universalremote.core.RemoteDevice
import io.github.rakiir.universalremote.core.RemoteDeviceFactory
import io.github.rakiir.universalremote.core.ir.IrBlaster
import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalHttpClient
import io.github.rakiir.universalremote.core.net.WakeOnLan
import io.github.rakiir.universalremote.core.net.Waker
import io.github.rakiir.universalremote.protocols.androidtv.AndroidTvDevice
import io.github.rakiir.universalremote.protocols.bluetooth.BluetoothLink
import io.github.rakiir.universalremote.protocols.bluetooth.BluetoothRemoteDevice
import io.github.rakiir.universalremote.protocols.bravia.BraviaDevice
import io.github.rakiir.universalremote.protocols.common.ConnectedDevice
import io.github.rakiir.universalremote.protocols.common.NotPairedException
import io.github.rakiir.universalremote.protocols.common.PairingMethod
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.generic.DemoDevice
import io.github.rakiir.universalremote.protocols.generic.GenericHttpDevice
import io.github.rakiir.universalremote.protocols.infrared.IrDevice
import io.github.rakiir.universalremote.protocols.roku.RokuDevice
import io.github.rakiir.universalremote.protocols.samsung.SamsungDevice
import io.github.rakiir.universalremote.protocols.smartcast.SmartCastDevice
import io.github.rakiir.universalremote.protocols.vidaa.VidaaDevice
import io.github.rakiir.universalremote.protocols.webos.WebOsDevice

class UnsupportedProtocolException(protocolId: String) : IllegalArgumentException("Unsupported protocol '$protocolId'")

object Protocols {
    const val ROKU_ECP = "roku-ecp"
    const val GENERIC_HTTP = "generic-http"
    const val DEMO = "demo"
    const val SAMSUNG_TIZEN = "samsung-tizen"
    const val LG_WEBOS = "lg-webos"
    const val SONY_BRAVIA = "sony-bravia"
    const val VIZIO_SMARTCAST = "vizio-smartcast"
    const val ANDROID_TV = "android-tv"
    const val HISENSE_VIDAA = "hisense-vidaa"
    const val BLUETOOTH_HID = "bluetooth-hid"
    const val INFRARED = "infrared"

    /** Protocol ids that have an implementation in this build. The catalog may only reference these. */
    val IMPLEMENTED = setOf(
        ROKU_ECP, GENERIC_HTTP, DEMO, SAMSUNG_TIZEN, LG_WEBOS, SONY_BRAVIA, VIZIO_SMARTCAST, ANDROID_TV, HISENSE_VIDAA,
        BLUETOOTH_HID, INFRARED,
    )

    /** How to pair over the network, or null for protocols that need no such pairing. Paired protocols store a [TvCredential]. */
    fun pairingMethod(protocolId: String): PairingMethod? = when (protocolId) {
        SAMSUNG_TIZEN, LG_WEBOS -> PairingMethod.APPROVE_ON_TV
        VIZIO_SMARTCAST, ANDROID_TV, HISENSE_VIDAA -> PairingMethod.PIN_FROM_TV
        SONY_BRAVIA -> PairingMethod.KEY_FROM_TV_SETTINGS
        else -> null
    }
}

class ProtocolRegistry(
    private val http: LocalHttpClient = LocalHttpClient(),
    private val demo: DemoDevice = DemoDevice(),
    private val waker: Waker = WakeOnLan,
    private val bluetooth: BluetoothLink = BluetoothLink.UNAVAILABLE,
    infrared: IrBlaster = IrBlaster.UNAVAILABLE,
) : RemoteDeviceFactory {
    private val infrared = IrDevice(infrared)

    /** Devices that hold a connection for a few seconds, so repeated presses are fast. */
    private val connected = mutableMapOf<Pair<String, LocalEndpoint>, Pair<DeviceConnection, ConnectedDevice>>()

    override fun create(connection: DeviceConnection, onNewCredential: suspend (String) -> Unit): RemoteDevice = try {
        deviceFor(connection, onNewCredential)
    } catch (e: NotPairedException) {
        object : RemoteDevice {
            override suspend fun send(payload: String) = CommandResult.Failure(e.message.orEmpty())
            override suspend fun connect() = ConnectionResult.NeedsPairing(e.message.orEmpty())
        }
    }

    private fun deviceFor(
        connection: DeviceConnection,
        onNewCredential: suspend (String) -> Unit,
    ): RemoteDevice = when (connection.protocolId) {
        Protocols.ROKU_ECP -> RokuDevice(requireEndpoint(connection), http)
        Protocols.GENERIC_HTTP -> GenericHttpDevice(requireEndpoint(connection), http, connection.credential)
        Protocols.DEMO -> demo
        Protocols.SAMSUNG_TIZEN -> connected(connection) { endpoint, credential ->
            SamsungDevice(endpoint, credential, waker) { onNewCredential(it.encode()) }
        }
        Protocols.LG_WEBOS -> connected(connection) { endpoint, credential ->
            WebOsDevice(endpoint, credential, waker) { onNewCredential(it.encode()) }
        }
        Protocols.SONY_BRAVIA -> BraviaDevice(requireEndpoint(connection), http, TvCredential.decode(connection.credential))
        Protocols.VIZIO_SMARTCAST -> SmartCastDevice(requireEndpoint(connection), http, TvCredential.decode(connection.credential))
        Protocols.ANDROID_TV -> connected(connection) { endpoint, credential -> AndroidTvDevice(endpoint, credential) }
        Protocols.HISENSE_VIDAA -> connected(connection) { endpoint, credential -> VidaaDevice(endpoint, credential) }
        Protocols.BLUETOOTH_HID -> BluetoothRemoteDevice(connection.bluetoothAddress, bluetooth)
        Protocols.INFRARED -> infrared
        else -> throw UnsupportedProtocolException(connection.protocolId)
    }

    private fun connected(
        connection: DeviceConnection,
        build: (LocalEndpoint, TvCredential) -> ConnectedDevice,
    ): RemoteDevice = synchronized(connected) {
        val endpoint = requireEndpoint(connection)
        val credential = TvCredential.decode(connection.credential)
        val key = connection.protocolId to endpoint
        connected[key]?.let { (existing, device) ->
            if (existing == connection) return device
            device.close()
        }
        build(endpoint, credential).also { connected[key] = connection to it }
    }

    private fun requireEndpoint(connection: DeviceConnection) =
        connection.endpoint ?: throw IllegalArgumentException("This device needs a network address")
}
