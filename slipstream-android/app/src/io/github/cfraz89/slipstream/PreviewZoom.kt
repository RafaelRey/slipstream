package io.github.cfraz89.slipstream

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

private fun LayoutCoordinates.inWindow() = Rect(positionInWindow(), size.toSize())

private fun Activity.windowSize() = windowManager.currentWindowMetrics.bounds.run { width() to height() }

/** A preview in settings, recorded so its full-size activity can start from it. */
class Thumbnail(private val layer: GraphicsLayer) {
    private var bounds = Rect.Zero

    val modifier = Modifier
        .onGloballyPositioned { bounds = it.inWindow() }
        .drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        }

    /** Starts [intent], whose activity draws itself with a [PreviewZoom], out of this. */
    suspend fun open(activity: Activity, intent: Intent) {
        if (bounds.isEmpty) {
            activity.startActivity(intent)
            return
        }
        PreviewZoom.next = PreviewZoom.Origin(bounds, activity.windowSize(), layer.toImageBitmap())
        activity.startActivity(intent, ActivityOptions.makeCustomAnimation(activity, 0, 0).toBundle())
    }
}

/**
 * Grows [activity]'s preview out of the [Thumbnail] that opened it, and back into it on closing.
 * Opened any other way, or once recreated, it comes and goes as any activity.
 */
class PreviewZoom(private val activity: ComponentActivity, private val origin: Origin?) {
    class Origin(val bounds: Rect, val window: Pair<Int, Int>, val image: ImageBitmap)

    private enum class Stage { OPEN, CLOSING, CLOSED }

    companion object {
        private val CORNER = 12.dp

        /** For the activity being started. In memory, as its image is too big for an intent. */
        internal var next: Origin? = null

        fun take(activity: ComponentActivity, recreated: Boolean): PreviewZoom {
            val origin = next.takeUnless { recreated }
            next = null
            return PreviewZoom(activity, origin)
        }
    }

    private var stage by mutableStateOf(Stage.OPEN)
    private val progress = Animatable(if (origin == null) 1f else 0f)
    private var full by mutableStateOf<Rect?>(null)

    /** The thumbnail as it was when opened. */
    val image get() = origin?.image

    /** 0 at the thumbnail, 1 at full size. */
    val fraction get() = progress.value.coerceIn(0f, 1f)

    init {
        // No frames to animate with once stopped.
        activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && stage == Stage.CLOSING) closed()
        })
    }

    /** On the part of the page the thumbnail becomes. */
    val element: Modifier = if (origin == null) Modifier else Modifier
        .onGloballyPositioned { full = it.inWindow() }
        .graphicsLayer {
            val to = full?.takeUnless { it.isEmpty }
            if (to == null) {
                alpha = 0f
                return@graphicsLayer
            }
            val from = origin.bounds
            // Only its place may overshoot.
            val at = lerp(from, to, progress.value)
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = at.width / to.width
            scaleY = at.height / to.height
            val moved: Offset = at.topLeft - to.topLeft
            translationX = moved.x
            translationY = moved.y
            clip = fraction < 1f
            shape = RoundedCornerShape(lerp(CORNER.toPx(), 0f, fraction) / scaleX)
        }

    @Composable
    fun Animate() {
        BackHandler(origin != null) { activity.finish() }
        val motion = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
        LaunchedEffect(stage) {
            when (stage) {
                Stage.OPEN -> progress.animateTo(1f, motion)
                Stage.CLOSING -> {
                    progress.animateTo(0f, motion)
                    closed()
                }
                Stage.CLOSED -> {}
            }
        }
    }

    /** From the activity's `finish`: true while it zooms out, which finishes it again after. */
    fun closing(): Boolean {
        if (stage == Stage.CLOSING) return true
        if (stage == Stage.CLOSED || origin == null) return false
        // Hidden, or turned since: the thumbnail isn't where it was.
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || activity.windowSize() != origin.window) return false
        stage = Stage.CLOSING
        return true
    }

    private fun closed() {
        if (stage == Stage.CLOSED) return
        stage = Stage.CLOSED
        activity.finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(0, 0)
        }
    }
}
