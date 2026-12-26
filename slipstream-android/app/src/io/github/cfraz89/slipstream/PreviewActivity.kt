package io.github.cfraz89.slipstream

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.compose.ui.viewinterop.AndroidView
import io.github.cfraz89.slipstream.launcher.LauncherPreview
import io.github.cfraz89.slipstream.aa.AndroidAuto

/** The device's display, Slipstream's or Android Auto's, rendered on the phone. Closes when its app exits. */
class PreviewActivity : ComponentActivity(), ProfileEditor {
    override val editingProfile: String?
        get() = intent.getStringExtra(Profiles.EXTRA_PROFILE)
            ?: intent.getStringExtra(EXTRA_PROFILE_NAME)?.let { name -> Profiles.all(this).firstOrNull { it.name == name }?.id }

    companion object {
        private const val WATCH_MS = 500L
        /** Also for screenshots: `am start --ei width 1080 --ei height 600`. */
        private const val EXTRA_WIDTH = "width"
        private const val EXTRA_HEIGHT = "height"
        /** `--es profile Barbie`. */
        private const val EXTRA_PROFILE_NAME = "profile"

        /** At [panel], else the view's size. */
        fun intent(context: Context, panel: Pair<Int, Int>?): Intent =
            Intent(context, PreviewActivity::class.java).apply {
                panel?.let { (w, h) -> putExtra(EXTRA_WIDTH, w).putExtra(EXTRA_HEIGHT, h) }
            }
    }

    /** Defaults to the view's size. */
    private val panel by lazy {
        val w = intent.getIntExtra(EXTRA_WIDTH, 0)
        val h = intent.getIntExtra(EXTRA_HEIGHT, 0)
        if (w > 0 && h > 0) w to h else null
    }
    private var viewSize = 0 to 0

    private val main = Handler(Looper.getMainLooper())
    private var output: Surface? = null
    @Volatile private var opened: PreviewDisplay.Open? = null
    /** Distinguishes the app exiting from it not having started. */
    private var seenApp = false
    private val snackbars = SnackbarHostState()
    private lateinit var zoom: PreviewZoom
    /** The display has drawn, or failed to open: no need of the thumbnail over it. */
    private var settled by mutableStateOf(false)

    override fun finish() {
        if (zoom.closing()) closeDisplay() else super.finish()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        zoom = PreviewZoom.take(this, recreated = savedInstanceState != null)
        // Settings won't open it then; this is the shell's way in.
        if (PhoneRemoteActivity.connected) {
            Log.w("slipstream", "No preview while the device's connected")
            finish()
            return
        }
        window.setDecorFitsSystemWindows(false)
        LauncherPreview.onExit = { runOnUiThread(::finish) }
        setContent {
            SlipstreamTheme {
                zoom.Animate()
                val colors = MaterialTheme.colorScheme
                Surface(
                    Modifier.fillMaxSize().drawBehind { drawRect(colors.surface, alpha = zoom.fraction) },
                    color = Color.Transparent, contentColor = colors.onSurface,
                ) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        Box(Modifier.graphicsLayer { alpha = zoom.fraction }) { TopBar("Preview", ::finish) }
                        Box(
                            zoom.element.then(
                                panel?.let { (w, h) -> Modifier.fillMaxWidth().aspectRatio(w / h.toFloat()) }
                                    ?: Modifier.fillMaxWidth().weight(1f),
                            ),
                        ) {
                            AndroidView(
                                factory = { context ->
                                    TextureView(context).also { texture = it }.apply {
                                        surfaceTextureListener = textureListener
                                        setOnTouchListener { _, event -> touched(event) }
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                            val cover by animateFloatAsState(if (settled) 0f else 1f, label = "cover")
                            zoom.image?.takeIf { cover > 0f }?.let {
                                Image(it, null, Modifier.fillMaxSize().alpha(cover), contentScale = ContentScale.FillBounds)
                            }
                        }
                    }
                    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
                        SnackbarHost(snackbars)
                    }
                }
            }
        }
    }

    private val textureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, viewWidth: Int, viewHeight: Int) {
            viewSize = viewWidth to viewHeight
            val (width, height) = panel ?: (viewWidth to viewHeight)
            texture.setDefaultBufferSize(width, height)
            val out = Surface(texture)
            output = out
            PreviewDisplay.worker.execute {
                val open = PreviewDisplay.open(this@PreviewActivity, out, width, height)
                if (open == null) {
                    lifecycleScope.launch {
                        settled = true
                        snackbars.showSnackbar("Slipstream's service isn't running", duration = SnackbarDuration.Indefinite, withDismissAction = true)
                    }
                    return@execute
                }
                opened = open
                main.postDelayed(watchApp, WATCH_MS)
            }
        }

        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}

        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
            closeDisplay()
            return true
        }

        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
            settled = true
        }
    }

    /** The launcher reports its own exit sooner. */
    private val watchApp = object : Runnable {
        override fun run() {
            // A check in flight may return after the preview closed.
            if (isDestroyed) return
            PreviewDisplay.worker.execute {
                val top = Shell.topPackage()
                main.post {
                    if (isDestroyed) return@post
                    if (top != null) {
                        seenApp = true
                    } else if (seenApp) {
                        finish()
                        return@post
                    }
                    if (opened != null) main.postDelayed(this, WATCH_MS)
                }
            }
        }
    }

    /** Scaled from the view to the panel. */
    private fun touched(event: MotionEvent): Boolean {
        val t = opened?.touch ?: return true
        val (vw, vh) = viewSize
        val sx = panel?.let { it.first / vw.toFloat() } ?: 1f
        val sy = panel?.let { it.second / vh.toFloat() } ?: 1f
        fun send(action: Int, index: Int) =
            t.touch(action, event.getPointerId(index), event.getX(index) * sx, event.getY(index) * sy)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> send(Touch.DOWN, event.actionIndex)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> send(Touch.UP, event.actionIndex)
            MotionEvent.ACTION_MOVE -> for (i in 0 until event.pointerCount) send(Touch.MOVE, i)
            MotionEvent.ACTION_CANCEL -> for (i in 0 until event.pointerCount) send(Touch.UP, i)
        }
        return true
    }

    private var texture: TextureView? = null

    /** Android Auto's only stills come from what it streams. */
    private fun keepStill() {
        val id = editingProfile ?: return
        if (opened == null || SlipstreamMode.isOn(this) || !AndroidAuto.streaming) return
        val (width, height) = panel ?: return
        val frame = texture?.takeIf { it.isAvailable }?.getBitmap(width, height) ?: return
        DisplayStills.fromPreview(applicationContext, DisplayStills.key(this, id, width to height), frame)
    }

    /** Not waited on: the relay may be blocked on a frame only this thread delivers. */
    private fun closeDisplay() {
        keepStill()
        main.removeCallbacks(watchApp)
        // Queued after the open, so a display still opening gets closed too.
        PreviewDisplay.worker.execute {
            opened?.close?.run()
            opened = null
        }
        output?.release()
        output = null
    }

    /** Ahead of the page behind starting, which opens its own preview. */
    override fun onPause() {
        super.onPause()
        if (isFinishing) closeDisplay()
    }

    override fun onDestroy() {
        LauncherPreview.onExit = null
        main.removeCallbacks(watchApp)
        super.onDestroy()
    }
}
