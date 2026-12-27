package io.github.rakiir.universalremote.core.net

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/** Sends a wake-up signal to a TV that is in standby. */
fun interface Waker {
    fun wake(mac: String, address: InetAddress)
}

/**
 * Wake-on-LAN "magic packet". It is sent to the TV's own local address and to
 * the limited broadcast address 255.255.255.255, which routers never forward,
 * so it cannot leave the local network. It contains only the TV's MAC address.
 */
object WakeOnLan : Waker {
    private const val PORT = 9
    private val MAC = Regex("""^([0-9a-fA-F]{2}[:-]?){5}[0-9a-fA-F]{2}$""")

    fun isValidMac(mac: String): Boolean = MAC.matches(mac) && mac.any { it != '0' && it != ':' && it != '-' }

    fun packet(mac: String): ByteArray {
        require(isValidMac(mac)) { "Invalid MAC address" }
        val address = mac.filter { it != ':' && it != '-' }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        return ByteArray(6) { 0xff.toByte() } + (1..16).fold(ByteArray(0)) { acc, _ -> acc + address }
    }

    override fun wake(mac: String, address: InetAddress) {
        LocalNetworkPolicy.requireLocal(address)
        val packet = packet(mac)
        val broadcast = InetAddress.getByAddress(ByteArray(4) { 0xff.toByte() })
        DatagramSocket().use { socket ->
            socket.broadcast = true
            repeat(3) {
                socket.send(DatagramPacket(packet, packet.size, broadcast, PORT))
                // The unicast copy fails if the phone no longer knows how to reach the sleeping TV.
                runCatching { socket.send(DatagramPacket(packet, packet.size, address, PORT)) }
            }
        }
    }
}
