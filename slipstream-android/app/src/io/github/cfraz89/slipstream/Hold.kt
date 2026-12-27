package io.github.cfraz89.slipstream

import android.content.SharedPreferences

/** A paused device kept as a candidate after it unlinks, [until] wall clock. */
data class Hold(val address: String, val until: Long) {
    /** Projecting over WiFi, the device drops its link and relinks once Android Auto ends, so the hold renews. */
    fun next(now: Long, projecting: Boolean, holdMs: Long): Hold? = when {
        projecting -> copy(until = now + holdMs)
        now >= until -> null
        else -> this
    }
}

/** Devices a pause may be for: none while one that isn't disabled is linked. */
fun pausable(linked: List<String>, held: String?, disabled: (String) -> Boolean): List<String> =
    if (linked.any { !disabled(it) }) emptyList() else linked + listOfNotNull(held?.takeIf(disabled))

/** Keeps a [Hold] across restarts. */
class HoldStore(private val prefs: SharedPreferences) {
    fun read(): Hold? = prefs.getString(HELD, null)?.let { Hold(it, prefs.getLong(UNTIL, 0L)) }

    fun write(hold: Hold?) {
        prefs.edit().putString(HELD, hold?.address).putLong(UNTIL, hold?.until ?: 0L).apply()
    }

    private companion object {
        const val HELD = "held"
        const val UNTIL = "until"
    }
}
