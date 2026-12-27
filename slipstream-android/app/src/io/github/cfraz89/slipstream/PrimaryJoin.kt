package io.github.cfraz89.slipstream

/** How switching the phone's WiFi over to a device's AP went. */
enum class PrimaryJoin {
    JOINED,
    TIMED_OUT,

    /** No shell server, or Android refuses it: 13 and 14 keep connect-network for root. */
    UNAVAILABLE,
    ;

    companion object {
        /** From connect-network's output. */
        fun refused(output: String) = "SecurityException" in output
    }
}
