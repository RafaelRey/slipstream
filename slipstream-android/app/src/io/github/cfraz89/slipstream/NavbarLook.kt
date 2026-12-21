package io.github.cfraz89.slipstream

/**
 * How the navbar sits against what's under it. [flat]: square against an app. [solid]: opaque, the
 * app clear of it. [collapsed]: down to its grip.
 */
data class NavbarLook(val flat: Boolean, val solid: Boolean, val collapsed: Boolean) {
    companion object {
        /**
         * An app [covered] home, or a lone one fills it ([full]); it's [immersive]; the bar is
         * [vertical]; immersive apps collapse it ([grips]) unless [revealed] or the d-pad is on it.
         */
        fun of(
            covered: Boolean,
            full: Boolean,
            immersive: Boolean,
            vertical: Boolean,
            grips: Boolean,
            revealed: Boolean,
            focused: Boolean,
        ): NavbarLook {
            val flat = covered || full
            return NavbarLook(
                flat = flat,
                solid = flat && (immersive || vertical),
                collapsed = grips && flat && immersive && !revealed && !focused,
            )
        }
    }
}
