package io.github.cfraz89.slipstream

import io.github.cfraz89.slipstream.launcher.HomeBars.Focus
import io.github.cfraz89.slipstream.launcher.HomeBars.FocusState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeNavigationTest {
    private val app = "com.example.maps"
    private val home = "home.app"

    /** Side by side above a bottom bar: an app left, a widget right. */
    private val sideBySide = listOf(Pane(0, app, Bounds(0, 0, 500, 400)), Pane(1, null, Bounds(500, 0, 1000, 400)))
    private val bottomBar = listOf(
        Target(Focus.Back, Bounds(0, 400, 100, 480)),
        Target(Focus.Apps, Bounds(450, 400, 550, 480)),
        Target(Focus.Entry("a"), Bounds(600, 400, 700, 480)),
        Target(Focus.Entry("b"), Bounds(700, 400, 800, 480)),
    )

    /** Stacked left of a right-hand bar: a widget on top, an app below. */
    private val stacked = listOf(Pane(0, null, Bounds(0, 0, 900, 300)), Pane(1, app, Bounds(0, 300, 900, 600)))
    private val sideBar = listOf(
        Target(Focus.Back, Bounds(900, 0, 1000, 100)),
        Target(Focus.Apps, Bounds(900, 250, 1000, 350)),
        Target(Focus.Entry("a"), Bounds(900, 400, 1000, 500)),
    )

    private fun key(
        focus: Focus?,
        action: Action,
        panes: List<Pane> = sideBySide,
        navbar: List<Target> = bottomBar,
        before: Focus? = null,
        covered: Boolean = false,
        drawerOpen: Boolean = false,
        down: Boolean = true,
    ) = HomeNavigation.key(FocusState(focus, before), action, down, panes, navbar, covered, drawerOpen)

    private fun pane(index: Int, entered: Boolean = false) = Focus.Pane(index, entered)

    /** Focus alone, without the keys held. */
    private val FocusOutcome.where get() = state.copy(held = emptySet())

    /** Apps act on release, so a release goes where its press went. */
    @Test
    fun aClaimedPressHasItsReleaseClaimed() {
        val focuses = listOf(null, pane(0), pane(1), pane(0, entered = true), pane(1, entered = true)) +
            bottomBar.map { it.focus }
        val failures = focuses.flatMap { focus ->
            Action.entries.mapNotNull { action ->
                val press = key(focus, action, before = pane(0))
                if (!press.claimed) return@mapNotNull null
                val release = HomeNavigation.key(press.state, action, false, sideBySide, bottomBar, false, false)
                "$action from $focus".takeUnless { release.claimed }
            }
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun withTheDrawerOpenTheNavbarStillActs() {
        val toApps = key(null, Action.NAVBAR, drawerOpen = true)
        assertEquals(Focus.Apps, toApps.state.focus)
        val select = key(Focus.Apps, Action.SELECT, drawerOpen = true)
        assertEquals(FocusEffect.OpenDrawer, select.effect)
        assertEquals(Focus.Back, key(Focus.Apps, Action.LEFT, drawerOpen = true).state.focus)
    }

    @Test
    fun arrowsMoveBetweenSideBySidePanes() {
        assertEquals(pane(1), key(pane(0), Action.RIGHT).state.focus)
        assertEquals(pane(0), key(pane(1), Action.LEFT).state.focus)
    }

    @Test
    fun arrowsMoveBetweenStackedPanes() {
        assertEquals(pane(1), key(pane(0), Action.DOWN, stacked, sideBar).state.focus)
        assertEquals(pane(0), key(pane(1), Action.UP, stacked, sideBar).state.focus)
    }

    @Test
    fun paneToNavbarLandsOnTheFirstEntry() {
        assertEquals(Focus.Entry("a"), key(pane(0), Action.DOWN).state.focus)
        assertEquals(Focus.Entry("a"), key(pane(0), Action.RIGHT, stacked, sideBar).state.focus)
    }

    @Test
    fun paneToNavbarWithoutEntriesLandsOnApps() {
        val noEntries = bottomBar.filter { it.focus !is Focus.Entry }
        assertEquals(Focus.Apps, key(pane(0), Action.DOWN, navbar = noEntries).state.focus)
    }

    @Test
    fun arrowsMoveSpatiallyAlongTheBar() {
        assertEquals(Focus.Entry("b"), key(Focus.Entry("a"), Action.RIGHT).state.focus)
        assertEquals(Focus.Apps, key(Focus.Entry("a"), Action.LEFT).state.focus)
        assertEquals(Focus.Apps, key(Focus.Entry("a"), Action.UP, stacked, sideBar).state.focus)
    }

    @Test
    fun barToPanePrefersOneInLine() {
        assertEquals(pane(1), key(Focus.Entry("b"), Action.UP).state.focus)
        assertEquals(pane(0), key(Focus.Back, Action.UP).state.focus)
        assertEquals(pane(1), key(Focus.Entry("a"), Action.LEFT, stacked, sideBar).state.focus)
    }

    @Test
    fun noTargetThatWayStays() {
        assertEquals(pane(1), key(pane(1), Action.RIGHT).state.focus)
        assertTrue(key(pane(1), Action.RIGHT).claimed)
    }

    @Test
    fun anArrowWithNothingFocusedTakesTheFirstTarget() {
        assertEquals(pane(0), key(null, Action.RIGHT).state.focus)
    }

    @Test
    fun nextAndPreviousStepPanesThenTheBarInOrder() {
        val order = listOf(pane(0), pane(1), Focus.Back, Focus.Apps, Focus.Entry("a"), Focus.Entry("b"))
        var focus: Focus? = null
        for (expected in order + order.first()) {
            focus = key(focus, Action.NEXT).state.focus
            assertEquals(expected, focus)
        }
        assertEquals(Focus.Entry("b"), key(pane(0), Action.PREVIOUS).state.focus)
    }

    @Test
    fun barOrderIsByPositionNotListOrder() {
        val focus = key(pane(1), Action.NEXT, navbar = bottomBar.reversed()).state.focus
        assertEquals(Focus.Back, focus)
    }

    @Test
    fun selectEntersAPane() {
        val outcome = key(pane(1), Action.SELECT)
        assertEquals(pane(1, entered = true), outcome.state.focus)
        assertTrue(outcome.claimed)
        assertNull(outcome.effect)
    }

    @Test
    fun aTouchEntersAPane() {
        val state = HomeNavigation.touched(FocusState(Focus.Entry("a")), sideBySide[0])
        assertEquals(FocusState(pane(0, entered = true)), state)
    }

    @Test
    fun anEnteredAppPaneLetsKeysThroughUntilHome() {
        for (action in listOf(Action.LEFT, Action.SELECT, Action.BACK, Action.NEXT)) {
            val outcome = key(pane(0, entered = true), action)
            assertFalse("$action claimed", outcome.claimed)
            assertEquals(pane(0, entered = true), outcome.state.focus)
        }
        val home = key(pane(0, entered = true), Action.HOME)
        assertTrue(home.claimed)
        assertEquals(pane(0), home.state.focus)
    }

    @Test
    fun anEnteredWidgetPaneLeavesOnBackOrHome() {
        assertFalse(key(pane(1, entered = true), Action.LEFT).claimed)
        for (action in listOf(Action.BACK, Action.HOME)) {
            val outcome = key(pane(1, entered = true), action)
            assertTrue("$action not claimed", outcome.claimed)
            assertEquals(pane(1), outcome.state.focus)
        }
    }

    @Test
    fun navbarTakesFocusToAppsOnHomeAndReturnsIt() {
        val taken = key(pane(0, entered = true), Action.NAVBAR)
        assertEquals(FocusState(Focus.Apps, pane(0, entered = true)), taken.where)
        val back = HomeNavigation.key(taken.state, Action.NAVBAR, true, sideBySide, bottomBar, false, false)
        assertEquals(FocusState(pane(0, entered = true)), back.where)
    }

    @Test
    fun navbarOverAnAppTakesFocusToHome() {
        val overApp = listOf(Target(Focus.Back, Bounds(0, 400, 100, 480)), Target(Focus.Home, Bounds(450, 400, 550, 480)))
        val taken = key(null, Action.NAVBAR, navbar = overApp, covered = true)
        assertEquals(FocusState(Focus.Home, null), taken.where)
        assertTrue(taken.claimed)
        assertEquals(FocusState(), HomeNavigation.key(taken.state, Action.NAVBAR, true, sideBySide, overApp, true, false).where)
    }

    @Test
    fun navbarIdleReturnsTheFocus() {
        assertEquals(FocusState(pane(1)), HomeNavigation.idle(FocusState(Focus.Apps, pane(1))))
        assertEquals(FocusState(pane(1)), HomeNavigation.idle(FocusState(pane(1))))
    }

    @Test
    fun selectOnBackSendsBackAndRestores() {
        val outcome = key(Focus.Back, Action.SELECT, before = pane(0))
        assertEquals(FocusEffect.Back, outcome.effect)
        assertEquals(FocusState(pane(0)), outcome.where)
    }

    @Test
    fun selectOnOtherNavbarTargetsActsAndClears() {
        val effects = mapOf(
            Focus.Apps to FocusEffect.OpenDrawer,
            Focus.Home to FocusEffect.GoHome,
            Focus.Entry("a") to FocusEffect.Open("a"),
        )
        for ((focus, effect) in effects) {
            val navbar = bottomBar + Target(Focus.Home, Bounds(300, 400, 400, 480))
            val outcome = key(focus, Action.SELECT, navbar = navbar, before = pane(0))
            assertEquals(effect, outcome.effect)
            assertEquals(FocusState(), outcome.where)
        }
    }

    @Test
    fun backOnTheNavbarRestoresOffItClears() {
        assertEquals(FocusState(pane(1)), key(Focus.Apps, Action.BACK, before = pane(1)).where)
        assertEquals(FocusState(), key(pane(1), Action.BACK).where)
        assertFalse(key(null, Action.BACK).claimed)
    }

    @Test
    fun coveredOrDrawerOpenClearsAndClaimsNothing() {
        for ((covered, drawer) in listOf(true to false, false to true)) {
            val outcome = key(pane(0), Action.RIGHT, covered = covered, drawerOpen = drawer)
            assertEquals(FocusState(), outcome.where)
            assertFalse(outcome.claimed)
        }
    }

    @Test
    fun releasesAreClaimedWithoutMoving() {
        val press = key(pane(0), Action.RIGHT)
        val release = HomeNavigation.key(press.state, Action.RIGHT, false, sideBySide, bottomBar, false, false)
        assertTrue(release.claimed)
        assertEquals(press.state.focus, release.state.focus)
    }

    @Test
    fun aReleaseWhosePressReachedTheAppIsNotClaimed() {
        assertFalse(key(pane(0, entered = true), Action.SELECT, down = false).claimed)
        assertFalse(key(null, Action.BACK, down = false).claimed)
    }

    @Test
    fun keysFollowTheEnteredPane() {
        fun keys(focus: Focus?, before: Focus? = null) = HomeNavigation.keysTo(FocusState(focus, before), sideBySide, home)
        assertEquals(app, keys(pane(0, entered = true)))
        assertEquals(home, keys(pane(1, entered = true)))
        assertEquals(app, keys(Focus.Apps, before = pane(0, entered = true)))
        assertNull(keys(pane(0)))
        assertNull(keys(Focus.Apps, before = pane(0)))
        assertNull(keys(null))
    }
}
