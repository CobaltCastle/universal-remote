package io.github.rakiir.universalremote.protocols

import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.ConnectionResult
import io.github.rakiir.universalremote.core.DeviceConnection
import io.github.rakiir.universalremote.core.ir.IrBlaster
import io.github.rakiir.universalremote.core.ir.IrException
import io.github.rakiir.universalremote.protocols.infrared.IrPayload
import io.github.rakiir.universalremote.protocols.infrared.IrProtocol
import io.github.rakiir.universalremote.protocols.infrared.Nec
import io.github.rakiir.universalremote.protocols.infrared.Rc5
import io.github.rakiir.universalremote.protocols.infrared.Rc6
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Remembers what it was told to transmit. */
class FakeBlaster(
    override val isAvailable: Boolean = true,
    override val carrierRanges: List<IntRange> = emptyList(),
    private val failure: String? = null,
) : IrBlaster {
    val sent = mutableListOf<Pair<Int, IntArray>>()
    override suspend fun transmit(carrierHz: Int, pattern: IntArray) {
        failure?.let { throw IrException(it) }
        sent += carrierHz to pattern
    }
}

class InfraredTest {
    private val samples = listOf(
        "nec:04FB:02", "nec:20DF:1234", "samsung:0707:0F", "rc5:00:10", "rc5:1F:7F", "rc6:00:0D", "rc6:27:FF",
        "sony12:01:12", "sony15:97:23", "sony20:1F5A:7F", "sharp:01:14", "sharp:21:FF", "panasonic:80:00:20", "rca:F:2F",
    )

    private fun device(blaster: IrBlaster) = ProtocolRegistry(infrared = blaster).create(DeviceConnection(Protocols.INFRARED, null)) {}

    @Test fun everyEncodingReadsBack() {
        for (sample in samples) assertEquals(listOf(sample), IrProtocol.decodeAll(IrPayload.parse(sample).pattern))
    }

    /** Receivers stretch marks and shorten spaces, and never measure exactly. */
    @Test fun recordedSignalsAreDecodedDespiteNoise() {
        val random = Random(7)
        for (sample in samples) repeat(20) {
            val recorded = IrPayload.parse(sample).pattern.mapIndexed { i, time ->
                time + (if (i % 2 == 0) 45 else -45) + random.nextInt(-40, 41)
            }.toIntArray()
            assertTrue(sample, sample in IrProtocol.decodeAll(recorded))
        }
    }

    @Test fun damagedSignalsAreNotDecoded() {
        assertEquals(emptyList<String>(), IrProtocol.decodeAll(intArrayOf()))
        assertEquals(emptyList<String>(), IrProtocol.decodeAll(intArrayOf(9_000, 4_500, 560, 560)))
        for (sample in samples) {
            val pattern = IrPayload.parse(sample).pattern
            assertFalse(sample, sample in IrProtocol.decodeAll(pattern.copyOf(20)))
        }
        // The inverse of the command no longer matches, so this is not what a Samsung TV would accept.
        val broken = IrPayload.parse("samsung:0707:0F").pattern.also { it[2 + 2 * 16 + 1] = 560 }
        assertEquals(emptyList<String>(), IrProtocol.decodeAll(broken))
    }

    /** Volume up of an LG TV: 04 FB 02 FD, least significant bit first. */
    @Test fun necTimesAreExact() {
        val pattern = Nec.encode(listOf(0x04FB, 0x02))
        assertArrayEquals(intArrayOf(9_000, 4_500, 562, 562, 562, 562, 562, 1_687, 562, 562), pattern.copyOf(10))
        assertEquals(68, pattern.size)
        assertEquals("a frame takes 108 ms", 108_000, pattern.sum())
    }

    @Test fun sonyRepeatsTheFrame() {
        val pattern = IrPayload.parse("sony12:01:12").pattern
        assertEquals(3 * 45_000, pattern.sum())
        assertArrayEquals(pattern.copyOf(pattern.size / 3), pattern.copyOfRange(pattern.size / 3, 2 * pattern.size / 3))
        // Command 0x12 is sent as 0100100, address 1 as 10000.
        val marks = pattern.filterIndexed { i, _ -> i % 2 == 0 }.take(13)
        assertEquals(listOf(2_400, 600, 1_200, 600, 600, 1_200, 600, 600, 1_200, 600, 600, 600, 600), marks)
    }

    /** RC-5 volume up, `11 0 00000 010000`: the example of its specification, without the silence at the start. */
    @Test fun rc5IsBiphase() {
        val pattern = Rc5.encode(listOf(0, 0x10))
        assertArrayEquals(
            intArrayOf(889, 889, 1_778, 889, 889, 889, 889, 889, 889, 889, 889, 889, 889, 889, 889, 1_778, 1_778, 889, 889, 889, 889, 889, 889),
            pattern.copyOf(pattern.size - 1),
        )
    }

    @Test fun togglesDoNotChangeTheCommand() {
        for (protocol in listOf(Rc5, Rc6)) {
            val (off, on) = listOf(false, true).map { protocol.encode(listOf(5, 0x23), it) }
            assertFalse(off.contentEquals(on))
            assertEquals(protocol.decode(off), protocol.decode(on))
        }
    }

    @Test fun everySignalFitsTheLimitsOfAndroid() {
        for (sample in samples + "raw:38000:9000,4500,560") {
            val signal = IrPayload.parse(sample)
            assertTrue(sample, signal.durationMicros < 2_000_000 && signal.pattern.all { it > 0 } && signal.carrierHz in 30_000..60_000)
        }
    }

    @Test fun commandsAreTransmitted() = runBlocking {
        val blaster = FakeBlaster(carrierRanges = listOf(36_000..40_000))
        val device = device(blaster)
        assertEquals("the phone cannot know whether a TV is there", ConnectionResult.Unverified, device.connect())
        assertEquals(CommandResult.Success, device.send("rc5:00:10"))
        assertEquals(CommandResult.Success, device.send("rc5:00:10"))
        assertEquals(CommandResult.Success, device.send("raw:38000:9000,4500,560"))
        assertEquals(listOf(36_000, 36_000, 38_000), blaster.sent.map { it.first })
        assertFalse("a second press is not a held button", blaster.sent[0].second.contentEquals(blaster.sent[1].second))
        assertTrue("56 kHz is out of range", device.send("rca:F:2F") is CommandResult.Failure)
        assertEquals(CommandResult.Success, device.send("rca:F:2F@38000"))
    }

    @Test fun problemsAreReported() = runBlocking {
        val none = device(FakeBlaster(isAvailable = false))
        assertEquals(CommandResult.Failure("This phone has no infrared transmitter"), none.send("nec:04FB:02"))
        assertTrue(none.connect() is ConnectionResult.Failed)
        assertEquals(CommandResult.Failure("busy"), device(FakeBlaster(failure = "busy")).send("nec:04FB:02"))
        val blaster = FakeBlaster()
        listOf(
            "", "nec", "nec:04FB", "nec:04FB:XYZ", "nec:4FB:02", "nec:04FB:02:03", "morse:01:02", "sony12:FF:01", "rc5:00:FF", "nec:04FB:02@5",
            "raw:38000:", "raw:38000:9000", "raw:38000:9000,-1", "raw:38000:1999999,2", "raw:1:9000,4500", "raw:38000:${"1,".repeat(1024)}1",
        ).forEach { assertTrue(it, device(blaster).send(it) is CommandResult.Failure) }
        assertTrue(blaster.sent.isEmpty())
    }
}
