package io.github.cfraz89.slipstream

/** Tries at bringing something to [goal], the last at [at] ms. A few come at once, for one still starting. */
data class Attempts<T>(val goal: T, val count: Int, val at: Long) {
    companion object {
        private const val EAGER = 8
        private const val GAP_MS = 5_000L

        /** With the try due at [now] counted; null if none is. */
        fun <T> next(last: Attempts<T>?, goal: T, now: Long): Attempts<T>? = when {
            last == null || last.goal != goal -> Attempts(goal, 1, now)
            last.count < EAGER || now - last.at >= GAP_MS -> Attempts(goal, last.count + 1, now)
            else -> null
        }
    }
}
