package io.github.cfraz89.slipstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisconnectedTest {
    private val bike = Disconnected("AA:BB:CC:DD:EE:FF", linkedAt = 10_000L)
    private val goneMs = 30_000L

    @Test
    fun aLinkedDeviceStaysDisconnected() {
        assertEquals(bike.copy(linkedAt = 500_000L), bike.next(500_000L, true, goneMs))
    }

    @Test
    fun aDeviceRelinkingStraightAwayStaysDisconnected() {
        val away = bike.next(20_000L, false, goneMs)
        assertEquals(bike, away)
        assertEquals(bike.copy(linkedAt = 21_000L), away?.next(21_000L, true, goneMs))
    }

    @Test
    fun itEndsOnceTheDeviceHasBeenGone() {
        assertEquals(bike, bike.next(39_999L, false, goneMs))
        assertNull(bike.next(40_000L, false, goneMs))
    }

    @Test
    fun itHoldsOffOnlyThatDevice() {
        assertTrue(bike.holdsOff("aa:bb:cc:dd:ee:ff"))
        assertFalse(bike.holdsOff("00:11:22:33:44:55"))
    }
}
