package io.github.cfraz89.slipstream

/**
 * How the navbar sits against what's beside it. [flat]: square and opaque against an app.
 * [collapsed]: down to its grip. [dimmed]: a pane on home has the keys.
 */
data class NavbarLook(val flat: Boolean, val collapsed: Boolean, val dimmed: Boolean) {
    companion object {
        /**
         * An app [covered] home, or a lone one fills it ([full]); it's [immersive]; immersive apps
         * collapse the bar ([grips]) unless [revealed] or the d-pad is on it ([focused]). Home's
         * pane stays [entered] under an app.
         */
        fun of(
            covered: Boolean,
            full: Boolean,
            immersive: Boolean,
            grips: Boolean,
            revealed: Boolean,
            focused: Boolean,
            entered: Boolean,
        ): NavbarLook {
            val flat = covered || full
            return NavbarLook(
                flat,
                collapsed = grips && flat && immersive && !revealed && !focused,
                dimmed = entered && !flat,
            )
        }
    }
}
