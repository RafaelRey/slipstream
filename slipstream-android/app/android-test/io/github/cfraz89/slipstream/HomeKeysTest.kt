package io.github.cfraz89.slipstream

import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_HOME
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.cfraz89.slipstream.HomeDisplay.Companion.DOCKED
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.HomeBars.Focus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The phone remote's d-pad on home, with an app docked beside a widget. */
@RunWith(AndroidJUnit4::class)
class HomeKeysTest {
    @get:Rule val home = HomeDisplay()

    @Before
    fun ready() {
        home.awaitDocked()
        home.waitFor("the navbar's targets") { HomeFocus.navbar.keys.any { it == Focus.Apps } }
        HomeBars.focusState = HomeBars.FocusState()
    }

    private fun key(code: Int, down: Boolean) = DeviceDisplay.remote(home.context, code, down)

    private fun press(code: Int) {
        key(code, true)
        key(code, false)
    }

    private fun hold(code: Int) {
        key(code, true)
        Thread.sleep(HOLD_MS)
        key(code, false)
    }

    private fun awaitFocus(expected: Focus?) {
        home.waitFor("focus on $expected, at ${HomeBars.focus}", 5_000) { HomeBars.focus == expected }
    }

    private fun enterFirstPane() {
        press(KEYCODE_DPAD_RIGHT)
        awaitFocus(Focus.Pane(0))
        press(KEYCODE_DPAD_CENTER)
        awaitFocus(Focus.Pane(0, entered = true))
    }

    @Test
    fun theFirstArrowHighlightsTheFirstPane() {
        press(KEYCODE_DPAD_RIGHT)
        awaitFocus(Focus.Pane(0))
    }

    @Test
    fun arrowsMoveBetweenPanes() {
        press(KEYCODE_DPAD_RIGHT)
        awaitFocus(Focus.Pane(0))
        press(KEYCODE_DPAD_RIGHT)
        awaitFocus(Focus.Pane(1))
    }

    @Test
    fun downFromAPaneLandsOnTheFirstTaskbarEntryOrApps() {
        press(KEYCODE_DPAD_RIGHT)
        awaitFocus(Focus.Pane(0))
        val first = HomeFocus.navbar.entries.filter { it.key is Focus.Entry }.minByOrNull { it.value.left }?.key
        press(KEYCODE_DPAD_DOWN)
        awaitFocus(first ?: Focus.Apps)
    }

    @Test
    fun onlyTouchesInsidePanesEnterThem() {
        val bars = requireNotNull(HomeBars.current)
        val (first, second) = bars.split.map { it.rect }
        fun touch(x: Int, y: Int) = HomeFocus.touched((x + bars.view.left).toFloat(), (y + bars.view.top).toFloat())
        touch(first.centerX(), first.centerY())
        val entered = Focus.Pane(0, entered = true)
        awaitFocus(entered)
        touch((first.right + second.left) / 2, first.centerY())
        assertEquals(entered, HomeBars.focus)
        val apps = HomeFocus.navbar.getValue(Focus.Apps)
        touch(apps.centerX(), apps.centerY())
        assertEquals(entered, HomeBars.focus)
        touch(second.centerX(), second.centerY())
        awaitFocus(Focus.Pane(1, entered = true))
        press(KEYCODE_BACK)
        awaitFocus(Focus.Pane(1))
    }

    @Test
    fun centreTapSelectsOnlyOnRelease() {
        press(KEYCODE_DPAD_RIGHT)
        awaitFocus(Focus.Pane(0))
        key(KEYCODE_DPAD_CENTER, true)
        assertEquals(Focus.Pane(0), HomeBars.focus)
        key(KEYCODE_DPAD_CENTER, false)
        awaitFocus(Focus.Pane(0, entered = true))
    }

    @Test
    fun backLeavesHomeOpen() {
        val bars = requireNotNull(HomeBars.current)
        val widget = bars.split[1].rect
        val touch = DeviceDisplay.touch(0, 0, HomeDisplay.WIDTH, HomeDisplay.HEIGHT)
        // Focus follows a touch only once the server has made home focusable.
        home.waitFor("home to take keys") {
            for (action in listOf(Touch.DOWN, Touch.UP)) {
                touch.touch(action, 0, widget.exactCenterX() + bars.view.left, widget.exactCenterY() + bars.view.top)
            }
            home.hasKeys(APP_ID)
        }
        DeviceDisplay.key(home.context, KEYCODE_BACK)
        Thread.sleep(CLOSE_MS)
        assertTrue("home closed", home.taskVisible(HomeDisplay.LAUNCHER))
    }

    @Test
    fun selectEntersTheAppPane() = enterFirstPane()

    @Test
    fun backInAnEnteredAppPaneGoesToTheApp() {
        enterFirstPane()
        press(KEYCODE_BACK)
        home.waitFor("$DOCKED to take back and close") { home.bounds(DOCKED) == null }
    }

    @Test
    fun backWithNothingEnteredClearsTheHighlight() {
        press(KEYCODE_DPAD_RIGHT)
        awaitFocus(Focus.Pane(0))
        press(KEYCODE_BACK)
        awaitFocus(null)
        assertNotNull("$DOCKED closed", home.bounds(DOCKED))
    }

    @Test
    fun homeLeavesAnEnteredPane() {
        enterFirstPane()
        press(KEYCODE_HOME)
        awaitFocus(Focus.Pane(0))
    }

    @Test
    fun holdingTheCentreMovesToAppsWhenHome() {
        hold(KEYCODE_DPAD_CENTER)
        awaitFocus(Focus.Apps)
    }

    @Test
    fun holdingTheCentreAgainReturnsWithoutActing() {
        enterFirstPane()
        hold(KEYCODE_DPAD_CENTER)
        awaitFocus(Focus.Apps)
        hold(KEYCODE_DPAD_CENTER)
        awaitFocus(Focus.Pane(0, entered = true))
        assertEquals(false, HomeBars.drawerOpen)
    }

    @Test
    fun leftFromAppsGoesToBack() {
        hold(KEYCODE_DPAD_CENTER)
        awaitFocus(Focus.Apps)
        press(KEYCODE_DPAD_LEFT)
        awaitFocus(Focus.Back)
    }

    @Test
    fun theNavbarGivesUpWhenIdle() {
        enterFirstPane()
        hold(KEYCODE_DPAD_CENTER)
        awaitFocus(Focus.Apps)
        Thread.sleep(NAVBAR_IDLE_MS)
        awaitFocus(Focus.Pane(0, entered = true))
    }

    @Test
    fun selectingAppsOpensTheDrawerAndAgainClosesIt() {
        hold(KEYCODE_DPAD_CENTER)
        awaitFocus(Focus.Apps)
        press(KEYCODE_DPAD_CENTER)
        home.waitFor("the drawer to open", 5_000) { HomeBars.drawerOpen }
        hold(KEYCODE_DPAD_CENTER)
        awaitFocus(Focus.Apps)
        press(KEYCODE_DPAD_CENTER)
        home.waitFor("the drawer to close", 5_000) { !HomeBars.drawerOpen }
    }

    @Test
    fun homeClosesTheDrawer() {
        hold(KEYCODE_DPAD_CENTER)
        awaitFocus(Focus.Apps)
        press(KEYCODE_DPAD_CENTER)
        home.waitFor("the drawer to open", 5_000) { HomeBars.drawerOpen }
        press(KEYCODE_HOME)
        home.waitFor("the drawer to close", 5_000) { !HomeBars.drawerOpen }
        press(KEYCODE_DPAD_RIGHT)
        awaitFocus(Focus.Pane(0))
    }

    private companion object {
        /** Past the 0.6 s long press. */
        const val HOLD_MS = 900L
        /** Past the navbar's 8 s idle. */
        const val NAVBAR_IDLE_MS = 8_500L
        const val CLOSE_MS = 1_500L
    }
}
