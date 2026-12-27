package io.github.cfraz89.slipstream

/** The shell server's part of a stream's log line. */
class ServerStats {
    private var resizes = 0
    private var lastResize: String? = null
    private var refused = 0
    private var slowestFit = 0L

    /** [what] says the task and its bounds. */
    @Synchronized
    fun resized(what: String) {
        resizes++
        lastResize = what
    }

    /** Android refused a touch. */
    @Synchronized
    fun refused() {
        refused++
    }

    @Synchronized
    fun fitted(ms: Long) {
        slowestFit = maxOf(slowestFit, ms)
    }

    /** What happened since the last call. */
    @Synchronized
    fun take(): String {
        val last = lastResize?.let { " (last $it)" }.orEmpty()
        return "$resizes task resizes$last, slowest fit $slowestFit ms, $refused touches refused".also {
            resizes = 0
            lastResize = null
            refused = 0
            slowestFit = 0
        }
    }
}
