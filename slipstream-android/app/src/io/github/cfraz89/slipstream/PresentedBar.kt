package io.github.cfraz89.slipstream

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * [bar] in Compose on a private display the size of [strip], each frame handed to [draw] for the relay
 * to show beside the display; touches go straight to its views.
 */
class PresentedBar(
    context: Context,
    private val strip: Rect,
    bar: Navbar.Bar,
    private val draw: (Bitmap) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val frames = HandlerThread("slipstream-bar").apply { start() }
    private val reader = ImageReader.newInstance(strip.width(), strip.height(), PixelFormat.RGBA_8888, 2)
    private val shown = BarWindow.Shown(context, strip)
    /** Main thread, like the rest of the window. */
    private var owner: Owner? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null

    /** The pointer held on the bar, or -1; on the caller's thread. */
    private var held = -1
    private var downAt = 0L

    init {
        reader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.use { draw(it.toBitmap()) } }, Handler(frames.looper))
        main.post {
            val d = context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
                "slipstream-bar", strip.width(), strip.height(), ScreenStream.density(context), reader.surface, 0,
            )
            display = d
            val owner = Owner().also { owner = it }
            presentation = Presentation(context, d.display).apply {
                window?.setBackgroundDrawable(ColorDrawable(android.graphics.Color.BLACK))
                setContentView(
                    ComposeView(this.context).apply {
                        setViewTreeLifecycleOwner(owner)
                        setViewTreeSavedStateRegistryOwner(owner)
                        setContent { shown.Content(bar) }
                    },
                )
                show()
            }
        }
    }

    /** [Touch] actions, one pointer at a time, as the bar has no multi-touch. */
    fun touch(action: Int, pointer: Int, panelX: Float, panelY: Float) {
        val motion = when (action) {
            Touch.DOWN -> {
                if (held != -1) return
                held = pointer
                downAt = SystemClock.uptimeMillis()
                MotionEvent.ACTION_DOWN
            }
            Touch.MOVE -> if (pointer == held) MotionEvent.ACTION_MOVE else return
            else -> {
                if (pointer != held) return
                held = -1
                MotionEvent.ACTION_UP
            }
        }
        val x = panelX - strip.left
        val y = panelY - strip.top
        val at = downAt
        main.post {
            val event = MotionEvent.obtain(at, SystemClock.uptimeMillis(), motion, x, y, 0)
            presentation?.window?.decorView?.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    fun close() {
        main.post {
            presentation?.dismiss()
            presentation = null
            display?.release()
            display = null
            shown.close()
            owner?.destroy()
            Handler(frames.looper).post {
                reader.close()
                frames.quitSafely()
            }
        }
    }

    private fun Image.toBitmap(): Bitmap {
        val plane = planes[0]
        val padded = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        return if (padded.width == width) padded else Bitmap.createBitmap(padded, 0, 0, width, height)
    }

    /** What Compose needs of a window's owner, resumed while shown. */
    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)

        init {
            saved.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }

        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

        fun destroy() {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}
