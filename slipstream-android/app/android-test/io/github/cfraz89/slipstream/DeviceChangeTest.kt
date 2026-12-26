package io.github.cfraz89.slipstream

import android.graphics.Rect
import android.view.inspector.WindowInspector
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.HomeBars.Focus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A session on a portrait device after a landscape one's, on the same display. */
@RunWith(AndroidJUnit4::class)
class DeviceChangeTest {
    @get:Rule val home = HomeDisplay()

    @After
    fun unfocus() {
        HomeBars.focusState = HomeBars.FocusState()
    }

    @Test
    fun onlyTheNewLayoutsPaneIsHighlighted() = home.onDevice(WIDTH, HEIGHT) {
        home.waitFor("home laid out") { HomeBars.current?.view == Rect(0, 0, WIDTH, HEIGHT) && home.bounds(APP_ID)?.width() == WIDTH }
        Thread.sleep(SETTLE_MS)
        HomeBars.focusState = HomeBars.FocusState(Focus.Pane(0))
        home.waitFor("a ring") { rings().isNotEmpty() }
        Thread.sleep(SETTLE_MS)
        val pane = HomeBars.current!!.split[0].rect
        assertEquals("rings ${rings()} for $pane", listOf(true), rings().map { it.contains(pane) })
    }

    /** Windows over home that are neither all of it, its bars nor a pane's corner. */
    private fun rings(): List<Rect> {
        val bars = HomeBars.current ?: return emptyList()
        return WindowInspector.getGlobalWindowViews().filter { it.display?.displayId == bars.displayId && it.isShown }.map {
            val at = IntArray(2).also(it::getLocationOnScreen)
            Rect(at[0], at[1], at[0] + it.width, at[1] + it.height)
        }.filter { it != bars.view && bars.panels.none { panel -> panel.rect == it } &&minOf(it.width(), it.height()) > CORNER }
    }

    private companion object {
        const val WIDTH = 800
        const val HEIGHT = 1056
        const val CORNER = 100
        const val SETTLE_MS = 1_500L
    }
}
