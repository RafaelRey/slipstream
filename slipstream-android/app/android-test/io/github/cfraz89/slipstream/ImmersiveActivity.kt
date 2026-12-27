package io.github.cfraz89.slipstream

import android.app.Activity
import android.view.WindowInsets

/** Hides the system bars. Runs without the app's classes, Kotlin's library among them. */
class ImmersiveActivity : Activity() {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        window.insetsController?.hide(WindowInsets.Type.systemBars())
    }
}
