package io.github.cfraz89.slipstream

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.RemoteControl.APPS
import io.github.cfraz89.slipstream.RemoteControl.MEDIA
import io.github.cfraz89.slipstream.RemoteControl.NAV
import io.github.cfraz89.slipstream.RemoteControl.REMOTE
import io.github.cfraz89.slipstream.RemoteLayout.Binding
import io.github.cfraz89.slipstream.RemoteLayout.Button
import io.github.cfraz89.slipstream.RemoteLayout.Direction
import io.github.cfraz89.slipstream.RemoteLayout.Pad
import io.github.cfraz89.slipstream.launcher.ShortcutGrid
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PhoneRemoteTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun onlyMediaAndRemoteCanShareARow() {
        for (tile in RemoteControl.entries) for (other in RemoteControl.entries) {
            assertEquals(setOf(tile, other) == setOf(REMOTE, MEDIA), tile.canJoin(listOf(other)))
            assertFalse(tile.canJoin(listOf(REMOTE, MEDIA)))
        }
        RemoteControl.setRows(context, listOf(listOf(NAV, MEDIA), listOf(APPS, REMOTE)))
        assertEquals(listOf(NAV, MEDIA, APPS, REMOTE).map { listOf(it) }, RemoteControl.rows(context))
        val rows = listOf(listOf(APPS), listOf(REMOTE, MEDIA), listOf(NAV))
        RemoteControl.setRows(context, rows)
        assertEquals(rows, RemoteControl.rows(context))
    }

    @Test
    fun spareHeightIncludesTheOuterGaps() {
        fun positions(height: Int) = IntArray(3).also {
            with(EvenGaps(32.dp)) { Density(1f).arrange(height, intArrayOf(40, 60, 80), it) }
        }
        assertArrayEquals(intArrayOf(40, 120, 220), positions(340))
        assertArrayEquals(intArrayOf(4, 76, 168), positions(252))
    }

    @Test
    fun shortcutsUseOnlyTheRowsNeededThenPage() {
        fun grid(count: Int) = ShortcutGrid.compact(count, 264f, 192f, 88f, 96f)
        assertEquals(1, grid(3).rows)
        assertEquals(2, grid(4).rows)
        assertEquals(1, grid(6).pages)
        assertEquals(2, grid(7).pages)
        assertEquals(6, grid(7).perPage)
    }

    @Test
    fun switchingToButtonsAvoidsEveryOccupiedMapping() {
        val pad = Pad(1, 0, 0)
        val layout = RemoteLayout(listOf(pad, Button(2, 3, 0, Binding.of(0))))
        val buttons = requireNotNull(layout.buttonMode(pad))
        assertEquals(
            listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER),
            Direction.entries.map(pad::code),
        )
        val codes = Direction.entries.map(buttons::code)
        assertEquals(5, codes.distinct().size)
        assertTrue(codes.all { it in KeyEvent.KEYCODE_BUTTON_2..KeyEvent.KEYCODE_BUTTON_16 })
        assertEquals(6, layout.with(buttons).freeButton())
        val crowded = RemoteLayout(List(12) { Button(it + 2L, it, 0, Binding.of(it), 1, 1) })
        assertNull(crowded.buttonMode(pad))
    }

    @Test
    fun gridRejectsOverlapsAndPreservesFaces() {
        val pad = Pad(1, 0, 0)
        val grid = RemoteLayout(listOf(pad))
        val button = Button(2, 0, 0, Binding(8, "Skip"), colour = RemoteLayout.Colour.BLUE)
        assertFalse(grid.fits(button))
        assertFalse(grid.fits(button.at(11, 0)))
        assertNull(pad.resized(0, 0, 3, 2))
        assertEquals(button.at(3, 0), grid.placed(button))
        val layout = grid.with(button.at(3, 0)).with(Button(3, 3, 2, Binding(9, icon = "chevron_up")))
        RemoteLayout.save(context, layout)
        assertEquals(layout, RemoteLayout.load(context))
    }

    @Test
    fun homeStaysAwakeForTwoMinutesFromTheLastTouchAndThroughoutASession() {
        val window = Robolectric.buildActivity(Activity::class.java).setup().get().window
        val main = Looper.getMainLooper()
        val awake = RemoteAwake(window, Handler(main))
        fun held() = window.attributes.flags and FLAG_KEEP_SCREEN_ON != 0
        awake.refresh(false)
        shadowOf(main).idleFor(Duration.ofSeconds(90))
        awake.refresh(false)
        shadowOf(main).idleFor(Duration.ofSeconds(119))
        assertTrue(held())
        shadowOf(main).idleFor(Duration.ofSeconds(1))
        assertFalse(held())
        awake.refresh(false)
        awake.refresh(true)
        shadowOf(main).idleFor(Duration.ofMinutes(3))
        assertTrue(held())
        awake.stop()
    }

    @Test
    fun dimmingDefaultsAndTouchRecovery() {
        assertTrue(RemoteDim.on(context))
        assertTrue(RemoteDim.auto(context))
        assertEquals(10, RemoteDim.timeout(context))
        assertEquals(33, RemoteDim.idle(context))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        fun brightness() = activity.window.attributes.screenBrightness
        fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        val dim = RemoteDim(activity) { true }
        dim.start()
        advance(9_900)
        assertEquals(-1f, brightness())
        dim.touched()
        advance(9_900)
        assertEquals(-1f, brightness())
        advance(1_200)
        assertTrue(brightness() in 0f..0.33f)
        dim.touched()
        advance(1_200)
        assertEquals(-1f, brightness())
        dim.stop()
    }
}
