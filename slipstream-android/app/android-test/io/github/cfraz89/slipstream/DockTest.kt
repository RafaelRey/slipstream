package io.github.cfraz89.slipstream

import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.cfraz89.slipstream.HomeDisplay.Companion.DOCKED
import io.github.cfraz89.slipstream.HomeDisplay.Companion.WIDTH
import io.github.cfraz89.slipstream.launcher.AllAppsActivity
import io.github.cfraz89.slipstream.launcher.HomeBars
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** An app docked beside a widget. */
@RunWith(AndroidJUnit4::class)
class DockTest {
    @get:Rule val home = HomeDisplay()

    @Test
    fun theDockedAppOpensInItsPane() {
        home.awaitDocked()
        assertTrue("covers home", !Shell.coversHome())
    }

    @Test
    fun theDockedAppClosedWithBackReopensInItsPane() {
        val docked = home.awaitDocked()
        Shell.keysTo(DOCKED)
        home.awaitKeys(DOCKED)
        // Settings may have a page open over its first.
        var nextBack = 0L
        home.waitFor("$DOCKED to close") {
            val closed = home.bounds(DOCKED) == null
            if (!closed && SystemClock.uptimeMillis() >= nextBack) {
                Shell.active!!.key(KeyEvent.KEYCODE_BACK, true, 0)
                Shell.active!!.key(KeyEvent.KEYCODE_BACK, false, 0)
                nextBack = SystemClock.uptimeMillis() + BACK_GAP_MS
            }
            closed
        }
        Shell.keysTo(null)
        home.waitFor("$DOCKED to reopen", REOPEN_WAIT_MS) { home.bounds(DOCKED) != null }
        assertEquals(docked, home.awaitDocked())
    }

    /** As Settings opens a page of its own. */
    @Test
    fun aFullscreenTaskOfTheDockedAppIsDockedToo() {
        home.awaitDocked()
        val page = "$DOCKED/$DOCKED.Settings\$NetworkDashboardActivity"
        // NEW_TASK | MULTIPLE_TASK, fullscreen.
        home.sh("am start --display ${Shell.displayId} --windowingMode 1 -f 0x18000000 -n '$page'")
        try {
            home.waitFor(page) { home.taskVisible(page) }
            home.awaitDocked()
        } finally {
            // Leaves the next test one task to focus.
            home.closeTasks(page)
        }
    }

    /** Any one within the gap will do, as the device may be slow. */
    @Test
    fun theDockedAppOpensOnANewDisplayStraightAway() {
        val starts = mutableListOf<Long>()
        val opened = generateSequence {
            starts += SystemClock.uptimeMillis()
            home.replace()
            home.awaitDocked()
            SystemClock.uptimeMillis()
        }.take(NEW_DISPLAYS).toList()
        val gaps = opened.drop(1).zip(starts) { at, lastStart -> at - lastStart }
        assertTrue("$DOCKED took $gaps ms", gaps.any { it < REOPEN_MS })
    }

    @Test
    fun aPreviewLeavesTheDockedAppClosed() {
        home.preview {
            home.waitFor("home in the preview") { home.bounds(APP_ID) != null }
            val end = SystemClock.uptimeMillis() + REOPEN_MS + BACK_GAP_MS
            while (SystemClock.uptimeMillis() < end) {
                assertNull("$DOCKED opened", home.bounds(DOCKED))
                Thread.sleep(200)
            }
        }
        home.awaitDocked()
    }

    @Test
    fun switchingToItFromTheTaskbarMakesItFullscreen() {
        home.awaitDocked()
        DeviceDisplay.switchTo(home.context, DOCKED)
        val (navbar, status) = HomeBars.current!!.panels.map { it.flat!! }
        home.waitFor("$DOCKED filling the display between the bars") {
            home.bounds(DOCKED) == Rect(0, status.bottom, WIDTH, navbar.top)
        }
        home.waitFor("home covered") { Shell.coversHome() && HomeBars.current?.covered?.value == true }
        val recent = Shell.recentApps()
        assertTrue(DOCKED in recent)
        assertTrue(APP_ID !in recent)
        DeviceDisplay.allApps()
        home.waitFor("drawer over $DOCKED") {
            (HomeBars.drawerOpen || AllAppsActivity.isShowing) && Shell.coversHome()
        }
        DeviceDisplay.allApps()
        home.waitFor("drawer closed over $DOCKED") {
            !HomeBars.drawerOpen &&
                !home.taskVisible("${APP_ID}/${APP_ID}.launcher.AllAppsActivity") &&
                Shell.coversHome()
        }
    }

    private companion object {
        /** DisplayService's. */
        const val REOPEN_MS = 5_000L
        const val REOPEN_WAIT_MS = 20_000L
        const val BACK_GAP_MS = 3_000L
        const val NEW_DISPLAYS = 5
    }
}
