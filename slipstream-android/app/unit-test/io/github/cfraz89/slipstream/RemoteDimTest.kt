package io.github.cfraz89.slipstream

import io.github.cfraz89.slipstream.RemoteDim.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The phone remote's brightness; null leaves it to the system. */
class RemoteDimTest {
    private val floor = 1 / 255f
    private val delta = 1e-6f

    private fun target(mode: Mode, live: Boolean = true, active: Float? = 0.6f, system: Float = 0.4f, idle: Float = 0.33f) =
        RemoteDim.target(mode, live, active, system, idle)

    @Test
    fun offOrNotLiveReleasesIt() {
        assertNull(target(Mode.OFF))
        for (mode in Mode.entries) assertNull("$mode", target(mode, live = false))
    }

    @Test
    fun brightHoldsTheActiveLevel() {
        assertEquals(0.6f, target(Mode.BRIGHT)!!, delta)
    }

    @Test
    fun brightWithoutAnActiveLevelReleasesIt() {
        assertNull(target(Mode.BRIGHT, active = null))
    }

    @Test
    fun dimmedScalesTheActiveLevel() {
        assertEquals(0.6f * 0.33f, target(Mode.DIMMED)!!, delta)
    }

    @Test
    fun dimmedWithoutAnActiveLevelScalesTheSystems() {
        assertEquals(0.4f * 0.33f, target(Mode.DIMMED, active = null)!!, delta)
    }

    @Test
    fun neverDarkerThanTheFloor() {
        assertEquals(floor, target(Mode.DIMMED, active = 0.001f)!!, delta)
        assertEquals(floor, target(Mode.DIMMED, idle = 0f)!!, delta)
        assertEquals(floor, target(Mode.BRIGHT, active = 0f)!!, delta)
    }
}
