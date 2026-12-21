package io.github.cfraz89.slipstream

/** The one head unit the connection screen offers to connect, if any. */
sealed interface UnitOffer<out D> {
    data object None : UnitOffer<Nothing>

    /** A disabled unit asking to connect. */
    data class Enable(val address: String, val name: String) : UnitOffer<Nothing>

    /** An unpaired unit nearby. */
    data class Pair<D>(val device: D) : UnitOffer<D>

    companion object {
        /** Only while [waiting] for a connection; a unit asking comes before one found [unpaired]. */
        fun <D> of(waiting: Boolean, asking: kotlin.Pair<String, String>?, unpaired: D?): UnitOffer<D> = when {
            !waiting -> None
            asking != null -> Enable(asking.first, asking.second)
            unpaired != null -> Pair(unpaired)
            else -> None
        }
    }
}
