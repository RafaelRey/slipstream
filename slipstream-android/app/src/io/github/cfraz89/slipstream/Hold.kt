package io.github.cfraz89.slipstream

/** A paused unit kept as a candidate after it unlinks, [until] wall clock. */
data class Hold(val address: String, val until: Long) {
    /** Projecting over WiFi, the unit drops its link and relinks once Android Auto ends, so the hold renews. */
    fun next(now: Long, projecting: Boolean, holdMs: Long): Hold? = when {
        projecting -> copy(until = now + holdMs)
        now >= until -> null
        else -> this
    }
}
