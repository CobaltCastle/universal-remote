package io.github.rakiir.universalremote.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceTest {
    private val network = SavedConnection("n", "roku-ecp", "192.168.1.20", 8060)
    private val infrared = SavedConnection("i", "infrared", irProfileId = "roku-tv")

    @Test fun oneDeviceCanHaveSeveralConnections() {
        val tv = Device("1", "TV", "tv").with(network).with(infrared)
        assertEquals(listOf(network, infrared), tv.connections)
        assertEquals("the first stays preferred", network, tv.preferred)
        assertEquals(infrared, tv.with(infrared, preferred = true).preferred)
        val moved = network.copy(host = "192.168.1.30")
        assertEquals(listOf(moved, infrared), tv.with(moved).connections)
        assertNull(Device("2", "TV", "tv").preferred)
    }

    @Test fun identifiersAreNormalised() {
        val mac = DeviceIdentifier.of(IdentifierKind.MAC, "A0-B1-C2-D3-E4-F5")
        assertEquals("a0:b1:c2:d3:e4:f5", mac?.value)
        assertEquals(mac, DeviceIdentifier.of(IdentifierKind.MAC, " a0b1c2d3e4f5 "))
        assertNotEquals(mac, DeviceIdentifier.of(IdentifierKind.MAC, "a0b1c2d3e4f6"))
    }

    /** Values that many devices share would make different TVs look like one. */
    @Test fun placeholdersAreNotIdentifiers() {
        listOf("", " ", "0", "00000000", "unknown", "null", "12345678", "uuid:00000000-0000-0000-0000-000000000000").forEach {
            assertNull(it, DeviceIdentifier.of(IdentifierKind.SERIAL_NUMBER, it))
        }
        listOf("00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "02:00:00:00:00:00", "a0:b1:c2:d3:e4", "none").forEach {
            assertNull(it, DeviceIdentifier.of(IdentifierKind.MAC, it))
        }
    }
}
