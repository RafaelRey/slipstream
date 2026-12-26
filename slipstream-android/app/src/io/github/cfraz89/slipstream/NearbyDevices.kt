package io.github.cfraz89.slipstream

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A device the connection screen can act on. */
data class NearbyDevice(val address: String, val name: String, val state: State) {
    enum class State {
        /** Known but not allowed; it asked to connect. */
        DISABLED,

        /** By hand; see [Disconnected]. */
        DISCONNECTED,

        /** Found nearby, not paired. */
        UNPAIRED,

        /** Bonding, from here or started by the device. */
        PAIRING,
    }
}

/** The devices on offer, one entry per address, in the order they arrived. */
object NearbyDevices {
    var all by shared { mutableStateOf(emptyList<NearbyDevice>()) }
        private set

    @Synchronized
    fun put(device: NearbyDevice) {
        all = put(all, device)
    }

    /** Drops [address], or only while it's in [state]. */
    @Synchronized
    fun remove(address: String, state: NearbyDevice.State? = null) {
        all = remove(all, address, state)
    }

    @Synchronized
    fun removeAll(state: NearbyDevice.State) {
        all = all.filterNot { it.state == state }
    }

    @Synchronized
    fun settle(bonded: (String) -> Boolean, bonding: (String) -> Boolean) {
        all = settle(all, bonded, bonding)
    }

    /** In place of any entry for the same address. */
    fun put(devices: List<NearbyDevice>, device: NearbyDevice): List<NearbyDevice> {
        val at = devices.indexOfFirst { it.address.equals(device.address, ignoreCase = true) }
        return if (at < 0) devices + device else devices.toMutableList().apply { set(at, device) }
    }

    fun remove(devices: List<NearbyDevice>, address: String, state: NearbyDevice.State? = null) =
        devices.filterNot { it.address.equals(address, ignoreCase = true) && (state == null || it.state == state) }

    /** An unpaired device leaves once bonded; pairing ends when bonding does. */
    fun settle(devices: List<NearbyDevice>, bonded: (String) -> Boolean, bonding: (String) -> Boolean) = devices.filter {
        when (it.state) {
            NearbyDevice.State.DISABLED, NearbyDevice.State.DISCONNECTED -> true
            NearbyDevice.State.UNPAIRED -> !bonded(it.address) && !bonding(it.address)
            NearbyDevice.State.PAIRING -> bonding(it.address)
        }
    }

    /** The card's, only while waiting for a connection; pairing shows in the headline instead. */
    fun offered(devices: List<NearbyDevice>, waiting: Boolean) =
        if (waiting) devices.filter { it.state != NearbyDevice.State.PAIRING } else emptyList()

    /** For the headline. */
    fun pairing(devices: List<NearbyDevice>) = devices.firstOrNull { it.state == NearbyDevice.State.PAIRING }

    /** For the hint. */
    fun disconnected(devices: List<NearbyDevice>) = devices.firstOrNull { it.state == NearbyDevice.State.DISCONNECTED }
}
