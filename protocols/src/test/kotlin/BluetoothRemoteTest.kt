package io.github.rakiir.universalremote.protocols

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.DeviceConnection
import io.github.rakiir.universalremote.protocols.bluetooth.BluetoothException
import io.github.rakiir.universalremote.protocols.bluetooth.BluetoothLink
import io.github.rakiir.universalremote.protocols.bluetooth.HidDescriptor
import io.github.rakiir.universalremote.protocols.bluetooth.HidKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothRemoteTest {
    private val address = "AA:BB:CC:DD:EE:FF"

    private fun send(payload: String, to: String? = address, link: BluetoothLink) = runBlocking {
        ProtocolRegistry(bluetooth = link).create(DeviceConnection(Protocols.BLUETOOTH_HID, null, bluetoothAddress = to)) {}.send(payload)
    }

    @Test fun keysArePressedAndReleased() {
        val sent = mutableListOf<String>()
        val link = BluetoothLink { to, press, release ->
            listOf(press, release).forEach { sent += "$to ${it.id} " + it.data.joinToString("") { b -> "%02x".format(b) } }
        }
        listOf("ENTER", "HOME", "volume_up", "0", "consumer:0xE9").forEach { assertEquals(CommandResult.Success, send(it, link = link)) }
        assertEquals(
            listOf(
                "$address 1 0000280000000000", "$address 1 0000000000000000",
                "$address 2 2302", "$address 2 0000",
                "$address 2 e900", "$address 2 0000",
                "$address 1 0000270000000000", "$address 1 0000000000000000",
                "$address 2 e900", "$address 2 0000",
            ),
            sent,
        )
    }

    @Test fun problemsAreReportedAndNothingIsSent() {
        val unreachable = BluetoothLink { _, _, _ -> throw BluetoothException("TV is off") }
        assertEquals(CommandResult.Failure("TV is off"), send("HOME", link = unreachable))
        val never = BluetoothLink { _, _, _ -> error("must not be called") }
        assertTrue(send("HOME", to = null, link = never) is CommandResult.Failure)
        listOf("", "NOPE", "key:0", "key:0xFF", "consumer:0x29D", "consumer:", "consumer:-1").forEach {
            assertTrue(it, send(it, link = never) is CommandResult.Failure)
        }
    }

    /** A TV ignores a remote whose reports do not have exactly the size its descriptor announces. */
    @Test fun reportsMatchTheDescriptor() {
        val inputBits = inputBitsPerReport(HidDescriptor.BYTES)
        assertEquals(setOf(HidDescriptor.KEYBOARD_REPORT, HidDescriptor.CONSUMER_REPORT), inputBits.keys)
        listOf(HidKey.Keyboard(0x28), HidKey.Consumer(0xE9)).forEach { key ->
            listOf(key.press(), key.release()).forEach { assertEquals(inputBits[it.id], it.data.size * 8) }
        }
    }

    /** Reads the few HID item types that decide report sizes, and checks that collections are balanced. */
    private fun inputBitsPerReport(descriptor: ByteArray): Map<Int, Int> {
        val bits = mutableMapOf<Int, Int>()
        var reportId = 0; var size = 0; var count = 0; var depth = 0; var i = 0
        while (i < descriptor.size) {
            val prefix = descriptor[i].toInt() and 0xFF
            val length = intArrayOf(0, 1, 2, 4)[prefix and 3]
            val value = (0 until length).sumOf { (descriptor[i + 1 + it].toInt() and 0xFF) shl (8 * it) }
            when (prefix and 0xFC) {
                0x84 -> reportId = value
                0x74 -> size = value
                0x94 -> count = value
                0x80 -> bits.merge(reportId, size * count, Int::plus)
                0xA0 -> depth++
                0xC0 -> depth--
            }
            i += 1 + length
        }
        assertEquals(descriptor.size, i)
        assertEquals(0, depth)
        return bits
    }
}
