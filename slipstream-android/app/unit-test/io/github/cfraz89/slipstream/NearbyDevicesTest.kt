package io.github.cfraz89.slipstream

import io.github.cfraz89.slipstream.NearbyDevice.State.DISABLED
import io.github.cfraz89.slipstream.NearbyDevice.State.DISCONNECTED
import io.github.cfraz89.slipstream.NearbyDevice.State.PAIRING
import io.github.cfraz89.slipstream.NearbyDevice.State.UNPAIRED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NearbyDevicesTest {
    private val car = NearbyDevice("00:11:22:33:44:55", "Car", DISABLED)
    private val bike = NearbyDevice("AA:BB:CC:DD:EE:FF", "Bike", UNPAIRED)
    private val van = NearbyDevice("12:34:56:78:9A:BC", "Van", UNPAIRED)

    @Test
    fun everyDisabledAndUnpairedDeviceIsOffered() {
        assertEquals(listOf(car, bike, van), NearbyDevices.offered(listOf(car, bike, van), waiting = true))
    }

    @Test
    fun nothingIsOfferedUnlessWaiting() {
        assertEquals(emptyList<NearbyDevice>(), NearbyDevices.offered(listOf(car, bike), waiting = false))
    }

    @Test
    fun aPairingDeviceShowsInTheHeadlineNotTheCard() {
        val pairing = bike.copy(state = PAIRING)
        val devices = listOf(car, pairing, van)
        assertEquals(listOf(car, van), NearbyDevices.offered(devices, waiting = true))
        assertEquals(pairing, NearbyDevices.pairing(devices))
        assertNull(NearbyDevices.pairing(listOf(car, van)))
    }

    @Test
    fun aDisconnectedDeviceIsOfferedUntilRemoved() {
        val disconnected = bike.copy(state = DISCONNECTED)
        val devices = NearbyDevices.settle(listOf(car, disconnected), { true }, { false })
        assertEquals(listOf(car, disconnected), NearbyDevices.offered(devices, waiting = true))
        assertEquals(disconnected, NearbyDevices.disconnected(devices))
        assertNull(NearbyDevices.disconnected(listOf(car, van)))
    }

    @Test
    fun putAppendsInArrivalOrder() {
        assertEquals(listOf(car, bike, van), NearbyDevices.put(NearbyDevices.put(listOf(car), bike), van))
    }

    @Test
    fun putReplacesTheSameAddressInPlace() {
        val pairing = NearbyDevice(bike.address.lowercase(), "Bike", PAIRING)
        assertEquals(listOf(car, pairing, van), NearbyDevices.put(listOf(car, bike, van), pairing))
    }

    @Test
    fun removeDropsAnAddressWhateverItsCase() {
        assertEquals(listOf(car, van), NearbyDevices.remove(listOf(car, bike, van), bike.address.lowercase()))
    }

    @Test
    fun removeWithAStateOnlyWhileInIt() {
        val devices = listOf(car, bike)
        assertEquals(devices, NearbyDevices.remove(devices, bike.address, PAIRING))
        assertEquals(listOf(car), NearbyDevices.remove(devices, bike.address, UNPAIRED))
    }

    @Test
    fun aDisabledDeviceStaysWhateverItsBond() {
        for (bonded in listOf(false, true)) {
            for (bonding in listOf(false, true)) {
                assertEquals(listOf(car), NearbyDevices.settle(listOf(car), { bonded }, { bonding }))
            }
        }
    }

    @Test
    fun anUnpairedDeviceLeavesOnceBondingOrBonded() {
        assertEquals(listOf(bike), NearbyDevices.settle(listOf(bike), { false }, { false }))
        assertEquals(emptyList<NearbyDevice>(), NearbyDevices.settle(listOf(bike), { false }, { true }))
        assertEquals(emptyList<NearbyDevice>(), NearbyDevices.settle(listOf(bike), { true }, { false }))
    }

    @Test
    fun pairingEndsWhenBondingDoes() {
        val pairing = bike.copy(state = PAIRING)
        assertEquals(listOf(pairing), NearbyDevices.settle(listOf(pairing), { false }, { true }))
        assertEquals(emptyList<NearbyDevice>(), NearbyDevices.settle(listOf(pairing), { true }, { false }))
        assertEquals(emptyList<NearbyDevice>(), NearbyDevices.settle(listOf(pairing), { false }, { false }))
    }

    @Test
    fun settleJudgesEachDeviceByItsOwnAddress() {
        val pairing = van.copy(state = PAIRING)
        val bonding = setOf(pairing.address)
        val settled = NearbyDevices.settle(listOf(car, bike, pairing), { false }, { it in bonding })
        assertEquals(listOf(car, bike, pairing), settled)
    }
}
