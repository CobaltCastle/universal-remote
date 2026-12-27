package io.github.rakiir.universalremote

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.rakiir.universalremote.core.ir.IrException
import io.github.rakiir.universalremote.infrared.PhoneIrBlaster
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

/** The emulator has no infrared transmitter, like most phones. */
@RunWith(AndroidJUnit4::class)
class InfraredTest {
    private val blaster = PhoneIrBlaster(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test fun missingHardwareIsDetected() = runTest {
        assumeFalse(blaster.isAvailable)
        assertEquals(emptyList<IntRange>(), blaster.carrierRanges)
        assertFalse(blaster.supports(38_000))
        assertTrue(runCatching { blaster.transmit(38_000, intArrayOf(9_000, 4_500)) }.exceptionOrNull() is IrException)
    }
}
