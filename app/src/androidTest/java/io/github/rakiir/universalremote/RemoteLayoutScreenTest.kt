package io.github.rakiir.universalremote

import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.rakiir.universalremote.data.RemoteButtonEntity
import io.github.rakiir.universalremote.data.RemoteLayoutEntity
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.SavedConnection
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Builds a custom remote on the screen with real touches. */
@RunWith(AndroidJUnit4::class)
class RemoteLayoutScreenTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val screen: UiAutomation = instrumentation.uiAutomation
    private val container = (instrumentation.targetContext.applicationContext as UniversalRemoteApp).container
    private val remotes = container.database.remotes()
    private lateinit var app: ActivityScenario<MainActivity>

    @Before fun setUp() {
        runBlocking {
            container.devices.save(Device(DEVICE, "Layout test TV", "tv", "demo", "demo-tv").with(SavedConnection(DEVICE, "demo")))
            remotes.upsertLayout(RemoteLayoutEntity(LAYOUT, "Layout test"))
            // From before buttons had a place.
            remotes.upsertButtons(listOf(RemoteButtonEntity("$LAYOUT-1", LAYOUT, 0, "Mute", DEVICE, "Mute")))
        }
        app = ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun tearDown() {
        app.close()
        runBlocking {
            remotes.deleteLayout(LAYOUT)
            container.devices.delete(DEVICE)
        }
    }

    @Test fun buttonsAreAddedChangedAndDragged() {
        // The app opens with the remotes.
        tap("Layout test")
        waitFor("a place for the old button") { button("Mute")?.x }
        tap("Edit")
        // Until then a tap on a button would press it.
        waitFor("the editor") { find("Done") }

        tap("Mute")
        tap("Triangle")
        tap("Rotate clockwise")
        tap("Rotate clockwise")
        tap("Rotate counterclockwise")
        tap("Blue")
        waitFor("the new look") { button("Mute")?.takeIf { it.shape == "triangle" && it.rotation == 45 && it.color == "blue" } }
        waitFor("the new rotation on the screen") { nodes().firstOrNull { it.text?.toString() == "45°" } }

        tap("+ Group")
        tap("Direction pad")
        tap("Layout test TV")
        waitFor("the direction pad") { buttons().takeIf { it.size == 6 } }
        screenshot("layout-edit")

        tap("+ Group")
        tap("Power on/off")
        tap("Layout test TV")
        val power = waitFor("the power button") { buttons().firstOrNull { it.commandPayload == "Power" } }
        assertEquals(null, power.groupId)
        tap("Select more")
        tap("Mute")
        tap("Space evenly")
        waitFor("a row") { button("Mute")!!.takeIf { mute -> mute.y == buttons().first { it.id == power.id }.y } }
        tap("Done")
        tap("Edit")

        val before = buttons().associateBy { it.id }
        drag("OK", 0, instrumentation.targetContext.resources.displayMetrics.heightPixels / 6)
        val after = waitFor("the group in its new place") { buttons().takeIf { it.first { b -> b.label == "OK" }.y != before.values.first { b -> b.label == "OK" }.y } }
        // The group moved as one, and only the group.
        val moves = after.groupBy { it.groupId }.mapValues { (_, members) -> members.map { Math.round(it.y!! - before.getValue(it.id).y!!) }.toSet() }
        assertEquals(setOf(0), moves[null])
        assertEquals(1, moves.filterKeys { it != null }.values.single().size)
        assertTrue(moves.filterKeys { it != null }.values.single().single() > 0)

        tap("Done")
        waitFor("the end of editing") { find("Edit") }
        screenshot("layout-done")
    }

    private fun buttons() = runBlocking { remotes.allButtons() }.filter { it.layoutId == LAYOUT }
    private fun button(label: String) = buttons().firstOrNull { it.label == label }

    private fun nodes() = screen.nodes()

    /** What can be tapped and has this text or description. */
    private fun find(name: String): AccessibilityNodeInfo? = nodes().firstNotNullOfOrNull { found ->
        if (found.text?.toString() != name && found.contentDescription?.toString() != name) null
        else generateSequence(found) { it.freshParent() }.firstOrNull { it.isClickable && it.isEnabled }
    }

    private fun tap(name: String) {
        waitFor(name) { find(name)?.takeIf { it.performAction(AccessibilityNodeInfo.ACTION_CLICK) } }
        runCatching { screen.waitForIdle(200, TIMEOUT_MILLIS) }
    }

    private fun drag(name: String, right: Int, down: Int) {
        val box = Rect().also { waitFor(name) { find(name) }.getBoundsInScreen(it) }
        val start = SystemClock.uptimeMillis()
        fun touch(action: Int, part: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, box.exactCenterX() + right * part, box.exactCenterY() + down * part, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            screen.injectInputEvent(event, true)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 0f)
        for (i in 1..20) { SystemClock.sleep(16); touch(MotionEvent.ACTION_MOVE, i / 20f) }
        touch(MotionEvent.ACTION_UP, 1f)
    }

    private fun <T : Any> waitFor(what: String, look: () -> T?): T {
        val end = SystemClock.uptimeMillis() + TIMEOUT_MILLIS
        while (true) {
            look()?.let { return it }
            if (SystemClock.uptimeMillis() > end) {
                screenshot("layout-failure")
                throw AssertionError("Not found: $what. On the screen: ${nodes().mapNotNull { it.contentDescription ?: it.text }}. Buttons: ${buttons()}")
            }
            SystemClock.sleep(100)
        }
    }

    /** Kept with the test results, where Gradle asks for them. */
    private fun screenshot(name: String) {
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        runCatching { screen.waitForIdle(300, TIMEOUT_MILLIS) }
        val picture = screen.takeScreenshot() ?: return
        File(folder).mkdirs()
        File(folder, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val DEVICE = "layout-test-tv"
        const val LAYOUT = "layout-test"
        const val TIMEOUT_MILLIS = 15_000L
    }
}
