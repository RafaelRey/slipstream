package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DockingTest {
    private val home = "home.app"
    private val maps = "com.example.maps"
    private val music = "com.example.music"
    private val other = "com.example.other"
    private val docks = setOf(maps, music)
    private val grace = 5_000L

    @Test
    fun aDockedAppSitsInItsDockUntilSwitchedTo() {
        assertTrue(Docking.docked(maps, docks, emptyMap()))
        assertFalse(Docking.docked(maps, docks, mapOf(maps to 0L)))
        assertFalse(Docking.docked(other, docks, emptyMap()))
        assertFalse(Docking.docked(null, docks, emptyMap()))
    }

    @Test
    fun onlyAnAppOutsideTheDocksCoversHome() {
        assertFalse(Docking.coversHome(null, docks, emptyMap(), home))
        assertFalse(Docking.coversHome(home, docks, emptyMap(), home))
        assertFalse(Docking.coversHome(maps, docks, emptyMap(), home))
        assertTrue(Docking.coversHome(maps, docks, mapOf(maps to 0L), home))
        assertTrue(Docking.coversHome(other, docks, emptyMap(), home))
    }

    @Test
    fun aSwitchedToAppStaysUndockedWhileItRuns() {
        val undocked = mapOf(maps to 0L)
        assertEquals(undocked, Docking.undocked(undocked, setOf(maps), 60_000L, grace))
    }

    @Test
    fun aSwitchedToAppGetsTimeToStart() {
        val undocked = mapOf(maps to 0L)
        assertEquals(undocked, Docking.undocked(undocked, emptySet(), grace - 1, grace))
    }

    @Test
    fun aClosedSwitchedToAppIsForgottenAfterTheGrace() {
        assertEquals(emptyMap<String, Long>(), Docking.undocked(mapOf(maps to 0L), emptySet(), grace, grace))
    }

    @Test
    fun reopensDockedAppsThatAreGoneWhileHomeShows() {
        val reopen = Docking.toReopen(listOf(maps, music), emptyMap(), setOf(music), true, emptyMap(), 60_000L, grace)
        assertEquals(listOf(maps), reopen)
    }

    @Test
    fun reopensNothingWhileHomeIsHidden() {
        assertEquals(emptyList<String>(), Docking.toReopen(listOf(maps), emptyMap(), emptySet(), false, emptyMap(), 60_000L, grace))
    }

    @Test
    fun aSwitchedToAppIsNotPulledBackIntoItsDock() {
        val reopen = Docking.toReopen(listOf(maps), mapOf(maps to 59_000L), emptySet(), true, emptyMap(), 60_000L, grace)
        assertEquals(emptyList<String>(), reopen)
    }

    @Test
    fun reopensAtMostOncePerGap() {
        fun at(now: Long) = Docking.toReopen(listOf(maps), emptyMap(), emptySet(), true, mapOf(maps to 10_000L), now, grace)
        assertEquals(emptyList<String>(), at(10_000L + grace - 1))
        assertEquals(listOf(maps), at(10_000L + grace))
    }

    /** Switched to from the taskbar, then closed: fullscreen meanwhile, back in its dock once gone. */
    @Test
    fun aClosedSwitchedToAppReturnsToItsDock() {
        var undocked = mapOf(maps to 0L)
        undocked = Docking.undocked(undocked, setOf(maps), 1_000L, grace)
        assertTrue(Docking.coversHome(maps, docks, undocked, home))

        undocked = Docking.undocked(undocked, emptySet(), 2_000L, grace)
        assertEquals(emptyList<String>(), Docking.toReopen(listOf(maps), undocked, emptySet(), true, emptyMap(), 2_000L, grace))

        undocked = Docking.undocked(undocked, emptySet(), 6_000L, grace)
        assertEquals(listOf(maps), Docking.toReopen(listOf(maps), undocked, emptySet(), true, emptyMap(), 6_000L, grace))
        assertTrue(Docking.docked(maps, docks, undocked))
    }

    @Test
    fun homeTakesTheKeysOnTopOrWhenChosen() {
        assertEquals(true, Docking.focusable(true, true, home, false, false, null, home))
        assertEquals(false, Docking.focusable(true, false, home, false, false, null, home))
        assertEquals(true, Docking.focusable(true, false, home, false, false, home, home))
        assertEquals(false, Docking.focusable(true, true, home, false, false, maps, home))
    }

    @Test
    fun aDockedAppTakesTheKeysUnlessAnotherWasChosen() {
        assertEquals(true, Docking.focusable(false, false, maps, true, false, null, home))
        assertEquals(true, Docking.focusable(false, false, maps, true, false, maps, home))
        assertEquals(false, Docking.focusable(false, false, maps, true, false, music, home))
    }

    @Test
    fun otherTasksAreLeftAloneUnlessOnceManaged() {
        assertEquals(true, Docking.focusable(false, true, maps, false, true, music, home))
        assertNull(Docking.focusable(false, true, other, false, false, null, home))
    }

    @Test
    fun anAppWithATaskOnTheDisplayIsRaised() {
        assertEquals(Docking.Open.RAISE, Docking.open(true, null, 10_000, 5_000))
        assertEquals(Docking.Open.RAISE, Docking.open(true, 9_000, 10_000, 5_000))
    }

    @Test
    fun anAppJustLaunchedIsLeftToStart() {
        assertEquals(Docking.Open.STARTING, Docking.open(false, 6_000, 10_000, 5_000))
    }

    @Test
    fun otherwiseItLaunches() {
        assertEquals(Docking.Open.LAUNCH, Docking.open(false, null, 10_000, 5_000))
        assertEquals(Docking.Open.LAUNCH, Docking.open(false, 5_000, 10_000, 5_000))
    }
}
