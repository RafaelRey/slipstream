package io.github.cfraz89.slipstream

/** A device disconnected by hand, or that failed authentication, left alone until it's been unlinked for a while; [linkedAt] is when it last had a link. */
data class Disconnected(val address: String, val linkedAt: Long) {
    /** Some devices relink moments after a session, so a brief gap doesn't end it. */
    fun next(now: Long, linked: Boolean, goneMs: Long): Disconnected? = when {
        linked -> copy(linkedAt = now)
        now - linkedAt >= goneMs -> null
        else -> this
    }

    fun holdsOff(address: String) = this.address.equals(address, ignoreCase = true)
}
