package io.github.cfraz89.slipstream

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A head unit the connection screen can act on. */
data class NearbyUnit(val address: String, val name: String, val state: State) {
    enum class State {
        /** Known but not allowed; it asked to connect. */
        DISABLED,

        /** Found nearby, not paired. */
        UNPAIRED,

        /** Bonding, from here or started by the unit. */
        PAIRING,
    }
}

/** The units on offer, one entry per address, in the order they arrived. */
object NearbyUnits {
    var all by mutableStateOf(emptyList<NearbyUnit>())
        private set

    @Synchronized
    fun put(unit: NearbyUnit) {
        all = put(all, unit)
    }

    /** Drops [address], or only while it's in [state]. */
    @Synchronized
    fun remove(address: String, state: NearbyUnit.State? = null) {
        all = remove(all, address, state)
    }

    @Synchronized
    fun removeAll(state: NearbyUnit.State) {
        all = all.filterNot { it.state == state }
    }

    @Synchronized
    fun settle(bonded: (String) -> Boolean, bonding: (String) -> Boolean) {
        all = settle(all, bonded, bonding)
    }

    /** In place of any entry for the same address. */
    fun put(units: List<NearbyUnit>, unit: NearbyUnit): List<NearbyUnit> {
        val at = units.indexOfFirst { it.address.equals(unit.address, ignoreCase = true) }
        return if (at < 0) units + unit else units.toMutableList().apply { set(at, unit) }
    }

    fun remove(units: List<NearbyUnit>, address: String, state: NearbyUnit.State? = null) =
        units.filterNot { it.address.equals(address, ignoreCase = true) && (state == null || it.state == state) }

    /** An unpaired unit leaves once bonded; pairing ends when bonding does. */
    fun settle(units: List<NearbyUnit>, bonded: (String) -> Boolean, bonding: (String) -> Boolean) = units.filter {
        when (it.state) {
            NearbyUnit.State.DISABLED -> true
            NearbyUnit.State.UNPAIRED -> !bonded(it.address) && !bonding(it.address)
            NearbyUnit.State.PAIRING -> bonding(it.address)
        }
    }

    /** The card's, only while waiting for a connection; pairing shows in the headline instead. */
    fun offered(units: List<NearbyUnit>, waiting: Boolean) =
        if (waiting) units.filter { it.state != NearbyUnit.State.PAIRING } else emptyList()

    /** For the headline. */
    fun pairing(units: List<NearbyUnit>) = units.firstOrNull { it.state == NearbyUnit.State.PAIRING }
}
