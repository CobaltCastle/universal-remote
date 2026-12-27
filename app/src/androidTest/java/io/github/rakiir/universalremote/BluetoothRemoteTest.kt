package io.github.rakiir.universalremote

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.rakiir.universalremote.bluetooth.BluetoothReadiness
import io.github.rakiir.universalremote.bluetooth.BluetoothRemote
import io.github.rakiir.universalremote.protocols.bluetooth.BluetoothException
import io.github.rakiir.universalremote.protocols.bluetooth.HidKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BluetoothRemoteTest {
    private val remote = BluetoothRemote(InstrumentationRegistry.getInstrumentation().targetContext)

    /** The test runner grants no Bluetooth permission, as on a fresh install: nothing may crash or be listed. */
    @Test fun withoutPermissionEverythingFailsPolitely() = runTest {
        assertNotEquals(BluetoothReadiness.READY, remote.readiness())
        assertEquals(emptyList<Any>(), remote.hosts().first())
        val key = HidKey.parse("HOME")
        val error = runCatching { remote.press("AA:BB:CC:DD:EE:FF", key.press(), key.release()) }.exceptionOrNull()
        assertTrue("$error", error is BluetoothException)
        remote.release()
    }
}
