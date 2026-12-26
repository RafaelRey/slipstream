package io.github.cfraz89.slipstream

import io.github.cfraz89.slipstream.Navbar.Kind.NAVBAR
import io.github.cfraz89.slipstream.Navbar.Kind.STATUS
import io.github.cfraz89.slipstream.Navbar.Part
import io.github.cfraz89.slipstream.Navbar.Part.BATTERY
import io.github.cfraz89.slipstream.Navbar.Part.BUTTONS
import io.github.cfraz89.slipstream.Navbar.Part.CLOCK
import io.github.cfraz89.slipstream.Navbar.Part.SIGNAL
import io.github.cfraz89.slipstream.Navbar.Part.SPACER
import io.github.cfraz89.slipstream.Navbar.Part.TASKBAR
import io.github.cfraz89.slipstream.Navbar.Part.TEMPERATURE
import org.junit.Assert.assertEquals
import org.junit.Test

class BarModulesTest {
    private val both = BarModules(BarModules.DEFAULT, setOf(NAVBAR, STATUS))

    @Test
    fun byDefaultTheStatusBarHasWhatFollowedTheTaskbar() {
        assertEquals(listOf(BUTTONS, TASKBAR), both.shown(NAVBAR))
        assertEquals(listOf(SPACER, SIGNAL, BATTERY, TEMPERATURE, CLOCK), both.shown(STATUS))
        assertEquals(listOf(SPACER), both.available())
    }

    @Test
    fun turnedOffItsModulesAreAvailable() {
        val off = both.turned(STATUS, false)
        assertEquals(emptyList<Part>(), off.shown(STATUS))
        assertEquals(listOf(SIGNAL, BATTERY, TEMPERATURE, CLOCK, SPACER), off.available())
    }

    @Test
    fun turnedBackOnItKeepsAllButWhatTheNavbarTook() {
        val back = both.turned(STATUS, false).with(NAVBAR, listOf(BUTTONS, TASKBAR, CLOCK)).turned(STATUS, true)
        assertEquals(listOf(BUTTONS, TASKBAR, CLOCK), back.shown(NAVBAR))
        assertEquals(listOf(SPACER, SIGNAL, BATTERY, TEMPERATURE), back.shown(STATUS))
        // Gone for good, not hidden until the navbar lets go.
        assertEquals(listOf(CLOCK, SPACER), back.with(NAVBAR, listOf(BUTTONS, TASKBAR)).available())
    }

    @Test
    fun aModuleTheNavbarTookAndGaveBackReturns() {
        val back = both.turned(STATUS, false).with(NAVBAR, listOf(BUTTONS, CLOCK)).with(NAVBAR, listOf(BUTTONS)).turned(STATUS, true)
        assertEquals(both.shown(STATUS), back.shown(STATUS))
    }

    @Test
    fun aModuleMovesBetweenBars() {
        val up = both.with(STATUS, listOf(BUTTONS, SPACER, CLOCK))
        assertEquals(listOf(TASKBAR), up.shown(NAVBAR))
        assertEquals(listOf(SIGNAL, BATTERY, TEMPERATURE, SPACER), up.available())
        val down = up.with(NAVBAR, listOf(BUTTONS, SPACER, TASKBAR))
        assertEquals(listOf(SPACER, CLOCK), down.shown(STATUS))
    }

    @Test
    fun aHiddenNavbarsModulesFitTheStatusBarUntilItReturns() {
        val alone = both.turned(NAVBAR, false).with(STATUS, listOf(BUTTONS, CLOCK))
        assertEquals(listOf(BUTTONS, CLOCK), alone.shown(STATUS))
        val back = alone.turned(NAVBAR, true)
        assertEquals(listOf(BUTTONS, TASKBAR), back.shown(NAVBAR))
        assertEquals(listOf(CLOCK), back.shown(STATUS))
    }

    @Test
    fun savedAsShown() {
        for (modules in listOf(both.held, mapOf(NAVBAR to emptyList(), STATUS to listOf(SPACER, CLOCK, SPACER)))) {
            assertEquals(modules, BarModules.parse(BarModules(modules, emptySet()).format()))
        }
    }
}
