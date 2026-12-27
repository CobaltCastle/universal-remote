package io.github.rakiir.universalremote

import android.app.UiAutomation
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.rakiir.universalremote.models.Device
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Goes through the guided setup on the screen, as a user would, with simulated
 * Roku TVs on this device. It works through Android's accessibility tree, so it
 * also shows that the screens can be used with a screen reader.
 */
@RunWith(AndroidJUnit4::class)
class TvSetupScreenTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val screen: UiAutomation = instrumentation.uiAutomation
    private val devices = (instrumentation.targetContext.applicationContext as UniversalRemoteApp).container.devices
    private val tvs = FakeRokuTvs()
    private lateinit var app: ActivityScenario<MainActivity>

    @Before fun setUp() {
        removeTestDevices()
        app = ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun tearDown() {
        app.close()
        tvs.close()
        removeTestDevices()
    }

    @Test fun twoIdenticalTvsAreSetUpAndControlledSeparately() {
        setUpRoku("127.0.0.1", "Bedroom TV")
        tap("Up")
        waitUntil("a command at the first TV") { tvs.commands == listOf("127.0.0.1 /keypress/Up") }
        screenshot("remote")
        back()

        setUpRoku("127.0.0.2", "Kitchen TV")
        tap("Up")
        waitUntil("a command at the second TV") { tvs.commands.lastOrNull() == "127.0.0.2 /keypress/Up" }

        val saved = testDevices()
        assertEquals(2, saved.size)
        assertEquals(2, saved.map { it.preferred?.host }.toSet().size)
        assertTrue(saved[0].identifiers.intersect(saved[1].identifiers).isEmpty())

        tap("Connections")
        find("+ Add a connection")
        screenshot("connections")
    }

    @Test fun anUnreachableTvEndsWithAnExplanation() {
        tap("+ Set up a TV")
        type("sam")
        screenshot("manufacturers")
        tap("Samsung")
        find("Which Samsung TV is it?")
        type("UN55KU6300")
        screenshot("models")
        tap("I don't know the model")
        find("Find the TV")
        screenshot("find")
        tap("Not listed: see what else is possible")
        find("Enter the TV's address")
        screenshot("nothing-found")
        assertEquals(emptyList<Device>(), testDevices())
    }

    private fun setUpRoku(address: String, name: String) {
        tap("+ Set up a TV")
        type("roku")
        tap("Roku")
        tap("I don't know the model")
        tap("Enter address")
        find("Address of the TV")
        type(address)
        tap("Check")
        find("Connect")
        type(name)
        screenshot("connect-$address")
        tap("Use Roku External Control Protocol")
        find("Connections")
    }

    private fun testDevices(): List<Device> = runBlocking { devices.devices.first() }.filter { it.preferred?.host?.startsWith("127.") == true || it.manufacturerId == "samsung" }
    private fun removeTestDevices() = runBlocking { testDevices().forEach { devices.delete(it.id) } }

    // The accessibility tree, without a further test library.

    private fun nodes(): List<AccessibilityNodeInfo> {
        val all = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null) return
            all += node
            for (i in 0 until node.childCount) visit(node.getChild(i))
        }
        visit(screen.rootInActiveWindow)
        return all
    }

    private fun <T : Any> waitFor(what: String, look: () -> T?): T {
        val end = SystemClock.uptimeMillis() + TIMEOUT_MILLIS
        while (true) {
            look()?.let { return it }
            if (SystemClock.uptimeMillis() > end) {
                screenshot("failure")
                throw AssertionError("Not found: $what. On the screen: ${nodes().mapNotNull { it.text }}")
            }
            SystemClock.sleep(100)
        }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) { waitFor(what) { true.takeIf { condition() } } }

    /** The app's text, not what is typed into a field. */
    private fun find(text: String): AccessibilityNodeInfo =
        waitFor(text) { nodes().firstOrNull { it.text?.toString() == text && !it.isEditable } }

    private fun tap(text: String) = waitUntil("a button \"$text\"") {
        nodes().filter { it.text?.toString() == text && !it.isEditable }.any { label ->
            generateSequence(label) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }

    /** Repeated until the text is there, because the field of the previous screen may still be in place. */
    private fun type(text: String) = waitUntil("\"$text\" in a text field") {
        val field = nodes().firstOrNull { it.isEditable }
        val value = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (field?.text?.toString() != text) field?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value)
        field?.text?.toString() == text
    }

    private fun back() = app.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    /** Kept with the test results, where Gradle asks for them. */
    private fun screenshot(name: String) {
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        runCatching { screen.waitForIdle(300, TIMEOUT_MILLIS) }
        val picture = screen.takeScreenshot() ?: return
        File(folder).mkdirs()
        File(folder, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Answers like a Roku TV on every loopback address, each with its own serial number. */
    private class FakeRokuTvs : AutoCloseable {
        val commands = CopyOnWriteArrayList<String>()
        private val server = ServerSocket(8060, 50, InetAddress.getByName("0.0.0.0"))

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) runCatching { server.accept() }.getOrNull()?.let { socket -> thread(isDaemon = true) { runCatching { socket.use(::answer) } } }
            }
        }

        private fun answer(socket: Socket) {
            val address = socket.localAddress.hostAddress.orEmpty()
            val reader = socket.getInputStream().bufferedReader()
            val (method, path) = (reader.readLine() ?: return).split(' ')
            while (!reader.readLine().isNullOrEmpty()) Unit
            if (method == "POST") commands += "$address $path"
            val body = if (path == "/query/device-info") {
                "<device-info><serial-number>X00${address.takeLast(1)}</serial-number><vendor-name>TCL</vendor-name>" +
                    "<model-name>55S535</model-name><user-device-name>TV</user-device-name></device-info>"
            } else ""
            socket.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                flush()
            }
        }

        override fun close() = server.close()
    }

    private companion object {
        const val TIMEOUT_MILLIS = 15_000L
    }
}
