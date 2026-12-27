package io.github.cfraz89.slipstream

import android.content.Context

/**
 * The phone's real Bluetooth address, which the CFMOTO checks in CarPlayAvailability; apps get a
 * placeholder. Saved so Android Auto works without the shell server.
 */
object BluetoothAddress {
    private const val KEY = "bluetooth_address"

    /** Blocks. */
    fun read(context: Context): PhoneAddress {
        val prefs = Profiles.global(context)
        val address = PhoneAddress(Shell.adapterAddress(), Shell.bluetoothAddress(), prefs.getString(KEY, null))
        address.real?.let { prefs.edit().putString(KEY, it).apply() }
        return address
    }

    fun known(context: Context) = AddressReading.of(Profiles.global(context).getString(KEY, null)) == AddressReading.REAL
}

enum class AddressReading {
    REAL, PLACEHOLDER, MALFORMED, MISSING;

    companion object {
        private val MAC = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")
        private val PLACEHOLDERS = setOf("02:00:00:00:00:00", "00:00:00:00:00:00", "FF:FF:FF:FF:FF:FF")

        fun of(address: String?) = when {
            // `settings get` prints null for an unset one.
            address.isNullOrEmpty() || address == "null" -> MISSING
            !MAC.matches(address) -> MALFORMED
            address.uppercase() in PLACEHOLDERS -> PLACEHOLDER
            else -> REAL
        }
    }
}

/** What each source gives: the Bluetooth service, the secure setting, and the last real one [saved]. */
data class PhoneAddress(val adapter: String?, val setting: String?, val saved: String?) {
    val real: String? = listOf(adapter, setting, saved).firstOrNull { AddressReading.of(it) == AddressReading.REAL }

    /** Without the address: logs leave the phone. */
    fun summary(): String = listOf("adapter" to adapter, "setting" to setting, "saved" to saved)
        .joinToString { (source, address) ->
            val reading = AddressReading.of(address)
            val differs = reading == AddressReading.REAL && !address.equals(real, ignoreCase = true)
            "$source ${reading.name.lowercase()}" + if (differs) " but different" else ""
        }
}
