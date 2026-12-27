package io.github.cfraz89.slipstream.launcher

import android.app.Activity
import android.view.Display
import android.view.WindowInsets
import android.view.WindowInsetsController

/** Hides the system bars on the device until swiped in. */
object SystemBars {
    fun onPhone(activity: Activity) = activity.display?.displayId == Display.DEFAULT_DISPLAY

    fun hide(activity: Activity) {
        if (onPhone(activity)) return
        val controller = activity.window.insetsController ?: return
        controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsets.Type.systemBars())
    }
}
