package io.github.cfraz89.slipstream

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Choreographer
import android.view.View

/** Changes colour every frame. Has no Kotlin library, which non-null parameters need. */
class AnimatedActivity : Activity(), Choreographer.FrameCallback {
    private var view: View? = null
    private var shade = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        view = View(this)
        setContentView(view)
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        shade = (shade + 1) % 256
        view?.setBackgroundColor(Color.rgb(shade, shade, shade))
        if (!isDestroyed) Choreographer.getInstance().postFrameCallback(this)
    }
}
