package io.github.cfraz89.slipstream

/** A search through several sources for a real MAC address; [readings] has those asked, in order. */
data class MacLookup(val real: String?, val readings: List<Pair<String, AddressReading>>) {
    /** Without the address: logs leave the phone. */
    fun summary(): String = readings.joinToString { (source, reading) -> "$source ${reading.name.lowercase()}" }

    companion object {
        /** Asks no further than the first real one. */
        fun through(vararg sources: Pair<String, () -> String?>): MacLookup {
            val readings = mutableListOf<Pair<String, AddressReading>>()
            for ((source, read) in sources) {
                val address = read()
                val reading = AddressReading.of(address)
                readings += source to reading
                if (reading == AddressReading.REAL) return MacLookup(address!!.uppercase(), readings)
            }
            return MacLookup(null, readings)
        }
    }
}
