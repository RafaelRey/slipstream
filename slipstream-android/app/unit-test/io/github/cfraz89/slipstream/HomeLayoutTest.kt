package io.github.cfraz89.slipstream

import android.app.Application
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Looper
import io.github.cfraz89.slipstream.Navbar.Edge
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.HomeBars.PaneLook
import io.github.cfraz89.slipstream.launcher.Prefs
import io.github.cfraz89.slipstream.launcher.SplitLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class HomeLayoutTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val wide = Rect(10, 20, 1210, 620)
    private val tall = Rect(10, 20, 610, 1220)

    @Test
    fun onlyAnEnteredPaneDimsItsNeighbour() {
        val pane = HomeBars.Focus.Pane(0)
        val entered = pane.copy(entered = true)
        assertEquals(PaneLook.HIGHLIGHTED, HomeBars.paneLook(pane, 0, false))
        assertEquals(PaneLook.NONE, HomeBars.paneLook(pane, 1, false))
        assertEquals(PaneLook.ENTERED, HomeBars.paneLook(entered, 0, false))
        assertEquals(PaneLook.DIMMED, HomeBars.paneLook(entered, 1, false))
        assertEquals(PaneLook.NONE, HomeBars.paneLook(entered, 0, true))
        assertEquals(PaneLook.NONE, HomeBars.paneLook(HomeBars.Focus.Apps, 0, false))
    }

    @Test
    fun splitAtEveryStepOnEitherAxis() {
        val steps = listOf(0f, 0.25f, 1f / 3, 0.5f, 2f / 3, 0.75f, 1f)
        assertEquals(steps, SplitLayout.SHARES)
        for (area in listOf(wide, tall)) for (stacked in listOf(null, true, false)) {
            for (share in steps.drop(1).dropLast(1)) {
                val layout = SplitLayout(stacked, share)
                val (a, b) = HomeBars.split(area, listOf("maps", Prefs.NOTIFICATIONS), 24, layout)
                assertEquals("maps", a.app)
                assertNull(b.app)
                assertEquals(24, a.header)
                if (stacked ?: (area == tall)) {
                    assertEquals(area.top + area.height() * share, (a.rect.bottom + b.rect.top) / 2f, 0.01f)
                    assertEquals(a.rect.left, b.rect.left)
                    assertTrue(a.rect.bottom < b.rect.top)
                } else {
                    assertEquals(area.left + area.width() * share, (a.rect.right + b.rect.left) / 2f, 0.01f)
                    assertEquals(a.rect.top, b.rect.top)
                    assertTrue(a.rect.right < b.rect.left)
                }
            }
        }
    }

    @Test
    fun onlyAnAppAloneFillsTheDisplay() {
        for ((share, index) in listOf(0f to 1, 1f to 0)) {
            val layout = SplitLayout(null, share)
            val app = HomeBars.split(wide, listOf("maps", "music"), 24, layout).single()
            assertEquals(index, app.index)
            assertTrue(app.full)
            assertEquals(0, app.header)
            assertEquals(wide, app.rect)
            val panel = HomeBars.split(wide, List(2) { Prefs.NOTIFICATIONS }, 24, layout).single()
            assertFalse(panel.full)
            assertEquals(24, panel.header)
        }
    }

    @Test
    fun autoFollowsOrientationAndExplicitEdgesStayPut() {
        assertEquals(Edge.LEFT, Navbar.placed(Edge.AUTO, 1200, 600))
        assertEquals(Edge.BOTTOM, Navbar.placed(Edge.AUTO, 600, 1200))
        for (edge in Edge.entries - Edge.AUTO) {
            assertEquals(edge, Navbar.placed(edge, 1200, 600))
            assertEquals(edge, Navbar.placed(edge, 600, 1200))
        }
    }

    @Test
    fun disablingTheBarsLeavesAllSpaceToApps() {
        Navbar.setModules(context, Navbar.modules(context).copy(on = emptySet()))
        val layout = Navbar.layout(context, wide)
        assertEquals(emptyList<Navbar.Bar>(), layout.bars)
        assertEquals(wide, layout.apps)
    }

    @Test
    fun theStatusBarSpansTheTopWithTheNavbarBelowIt() {
        for (edge in Edge.entries - Edge.AUTO) {
            Navbar.setEdge(context, edge)
            val layout = Navbar.layout(context, wide)
            val status = layout.status!!.rect
            assertEquals(Rect(wide.left, wide.top, wide.right, status.bottom), status)
            assertEquals(Navbar.thicknessAt(context, Navbar.Kind.STATUS, 100), status.height())
            assertTrue(layout.bar!!.thickness > 2 * status.height() - 1)
            for (rect in listOf(layout.bar.rect, layout.apps)) assertTrue("$edge", rect.top >= status.bottom && wide.contains(rect))
            assertFalse("$edge", Rect.intersects(layout.bar.rect, layout.apps))
        }
    }

    @Test
    fun eachBarHasItsSize() {
        val before = Navbar.layout(context, wide)
        Navbar.setSize(context, Navbar.Kind.STATUS, 200)
        val after = Navbar.layout(context, wide)
        assertTrue(after.status!!.thickness > before.status!!.thickness)
        assertEquals(before.bar!!.thickness, after.bar!!.thickness)
    }

    @Test
    fun gripSwipesMustStartNearTheEdgeAndTravelInward() {
        val view = Rect(0, 0, 800, 480)
        for (edge in Edge.entries - Edge.AUTO) {
            val grip = when (edge) {
                Edge.LEFT -> Rect(0, 0, 40, 480)
                Edge.RIGHT -> Rect(760, 0, 800, 480)
                Edge.TOP -> Rect(0, 0, 800, 40)
                else -> Rect(0, 440, 800, 480)
            }
            val swipe = BarWindow.GripSwipe(grip, view, 2f)
            val dx = (view.centerX() - grip.centerX()).compareTo(0)
            val dy = (view.centerY() - grip.centerY()).compareTo(0)
            fun starts(distance: Float) = swipe.starts(grip.centerX() + dx * distance, grip.centerY() + dy * distance)
            assertTrue(starts(20f + 62f))
            assertFalse(starts(20f + 66f))
            assertFalse(swipe.reveals(79f * dx, 79f * dy))
            assertFalse(swipe.reveals(-80f * dx, -80f * dy))
            assertFalse(swipe.reveals(100f * dy, 100f * dx))
            assertTrue(swipe.reveals(80f * dx, 80f * dy))
        }
    }

    @Test
    fun gripStaysOpenForFiveSecondsFromLastUse() {
        val main = shadowOf(Looper.getMainLooper())
        val scope = CoroutineScope(Dispatchers.Main)
        try {
            val grip = BarWindow.GripReveal(scope)
            assertFalse(grip.visible)
            grip.reveal()
            assertTrue(grip.visible)
            main.idleFor(Duration.ofSeconds(4))
            grip.reveal()
            main.idleFor(Duration.ofMillis(4_999))
            assertTrue(grip.visible)
            main.idleFor(Duration.ofMillis(1))
            assertFalse(grip.visible)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun launcherIsExcludedFromRecents() {
        val home = ComponentName(context, "io.github.cfraz89.slipstream.launcher.HomeActivity")
        val info = context.packageManager.getActivityInfo(home, 0)
        assertTrue(info.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
    }
}
