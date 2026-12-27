package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavbarLookTest {
    private data class Facts(
        val covered: Boolean = false, val full: Boolean = false, val immersive: Boolean = false,
        val grips: Boolean = false, val revealed: Boolean = false, val focused: Boolean = false,
        val entered: Boolean = false,
    ) {
        fun look() = NavbarLook.of(covered, full, immersive, grips, revealed, focused, entered)
    }

    private val every = (0 until 128).map { bits ->
        fun bit(i: Int) = bits shr i and 1 == 1
        Facts(bit(0), bit(1), bit(2), bit(3), bit(4), bit(5), bit(6))
    }

    @Test
    fun flatOverAnAppOrALoneFullApp() = every.forEach {
        assertEquals("$it", it.covered || it.full, it.look().flat)
    }

    @Test
    fun collapsedOnlyWhenGripsFlatImmersiveUnrevealedUnfocused() = every.forEach {
        val expected = it.grips && (it.covered || it.full) && it.immersive && !it.revealed && !it.focused
        assertEquals("$it", expected, it.look().collapsed)
    }

    @Test
    fun overHome() {
        val look = Facts(immersive = true, grips = true).look()
        assertEquals(NavbarLook(flat = false, collapsed = false, dimmed = false), look)
    }

    @Test
    fun immersiveAppCollapsesIt() {
        assertTrue(Facts(covered = true, immersive = true, grips = true).look().collapsed)
    }

    @Test
    fun revealOrFocusHoldsItOpen() {
        assertFalse(Facts(covered = true, immersive = true, grips = true, revealed = true).look().collapsed)
        assertFalse(Facts(covered = true, immersive = true, grips = true, focused = true).look().collapsed)
    }

    @Test
    fun noGripsNoCollapse() {
        assertFalse(Facts(covered = true, full = true, immersive = true).look().collapsed)
    }

    @Test
    fun anEnteredPaneDimsItOnlyOnHome() {
        assertTrue(Facts(entered = true).look().dimmed)
        assertFalse(Facts(covered = true, entered = true).look().dimmed)
        assertFalse(Facts().look().dimmed)
    }
}
