package io.github.cfraz89.slipstream

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch

/**
 * GL copy from the display into the encoder: places the picture in the view rectangle of the
 * panel, draws the bars and cues, and redraws a still screen so the encoder keeps producing frames.
 */
class Relay(
    private val output: Surface,
    private val width: Int,
    private val height: Int,
    /** Where the display's picture goes. */
    private val display: Rect,
    /** The bars, updated through [overlay] by index. */
    private val overlays: List<Overlay>,
    fps: Int,
) {
    /** [image] is drawn at [rect], the same size; over a [backdrop], its clear parts show it. */
    class Overlay(val rect: Rect, val image: Bitmap, val backdrop: Boolean = false)

    private val frameNs = 1_000_000_000L / fps
    private val viewX = display.left
    private val viewY = display.top
    private val viewWidth = display.width()
    private val viewHeight = display.height()
    /** The display with the bars. */
    private val screen = Rect(display).apply { overlays.forEach { union(it.rect) } }
    private val overlayTextures = IntArray(overlays.size)
    /** On the relay's thread. */
    private val backdrops = BooleanArray(overlays.size) { overlays[it].backdrop }

    private companion object {
        const val VERTEX = """
attribute vec2 pos;
uniform mat4 tex;
varying vec2 uv;
void main() {
  uv = (tex * vec4(pos * 0.5 + 0.5, 0.0, 1.0)).xy;
  gl_Position = vec4(pos, 0.0, 1.0);
}
"""
        const val FRAGMENT = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES frame;
varying vec2 uv;
void main() { gl_FragColor = texture2D(frame, uv); }
"""
        val QUAD = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        /** Flips y: Bitmap rows run top down. */
        const val BAR_VERTEX = """
attribute vec2 pos;
varying vec2 uv;
void main() {
  uv = vec2(pos.x * 0.5 + 0.5, 0.5 - pos.y * 0.5);
  gl_Position = vec4(pos, 0.0, 1.0);
}
"""
        const val BAR_FRAGMENT = """
precision mediump float;
uniform sampler2D bar;
varying vec2 uv;
void main() { gl_FragColor = texture2D(bar, uv); }
"""
        /** The display's picture mirrored into the overlay, blurred and dimmed; [display] in window pixels. */
        const val BACKDROP_FRAGMENT = """
#extension GL_OES_EGL_image_external : require
precision highp float;
uniform samplerExternalOES frame;
uniform mat4 tex;
uniform vec4 display;
uniform vec2 step;
void main() {
  vec2 q = (gl_FragCoord.xy - display.xy) / display.zw;
  q = 1.0 - abs(1.0 - abs(q));
  vec3 sum = vec3(0.0);
  for (int i = -3; i <= 3; i++) {
    for (int j = -3; j <= 3; j++) {
      vec2 s = clamp(q + vec2(float(i), float(j)) * step, 0.0, 1.0);
      sum += texture2D(frame, (tex * vec4(s, 0.0, 1.0)).xy).rgb;
    }
  }
  gl_FragColor = vec4(sum / 49.0 * 0.7, 1.0);
}
"""
        /** Between backdrop samples, in panel pixels: seven span the blur. */
        const val BACKDROP_STEP = 6f
        /** The bitmap uploads premultiplied, so alpha scales every channel. */
        const val CUE_FRAGMENT = """
precision mediump float;
uniform sampler2D cue;
uniform float alpha;
varying vec2 uv;
void main() { gl_FragColor = texture2D(cue, uv) * alpha; }
"""
        const val CUE_MS = 450L
        const val CUE_FRAME_MS = 33L
        const val IDLE_REDRAW_MS = 500L
        const val CAPTURE_WIDTH = 480

        fun link(vertex: String, fragment: String): Int {
            val program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, vertex))
            GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, fragment))
            GLES20.glLinkProgram(program)
            return program
        }

        fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            return shader
        }

        fun linearTexture(target: Int) {
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        }
    }

    private val thread = HandlerThread("slipstream-relay")
    private lateinit var handler: Handler
    private lateinit var eglDisplay: EGLDisplay
    private lateinit var eglContext: EGLContext
    private lateinit var eglSurface: EGLSurface
    private var texture: SurfaceTexture? = null
    private var input: Surface? = null
    private var frameTexture = 0
    private var program = 0
    /** GL reads the vertices from here at every draw, so it must outlive setUp. */
    private lateinit var quad: FloatBuffer
    private val matrix = FloatArray(16)
    /** The middle of the frame that's drawn, in texture coordinates; see [crop]. */
    private val crop = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    private val drawn = FloatArray(16)
    private var haveFrame = false
    private var lastDrawMs = 0L
    private var lastTimestampNs = 0L
    private var pendingCapture: ((Bitmap) -> Unit)? = null
    private var pendingScreen: ((Bitmap) -> Unit)? = null
    private var barProgram = 0
    private var backdropProgram = 0
    private var cueProgram = 0
    private var cueTexture = 0
    private var cueWidth = 0
    private var cueHeight = 0
    private var cueMs = CUE_MS
    /** 0 for none. */
    private var cueStartMs = 0L

    /** Returns the display's surface. */
    fun start(): Surface {
        thread.start()
        handler = Handler(thread.looper)
        val ready = CountDownLatch(1)
        handler.post {
            setUp()
            ready.countDown()
        }
        handler.postDelayed(idleRedraw, IDLE_REDRAW_MS)
        try {
            ready.await()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return input!!
    }

    private fun setUp() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, count, 0)
        eglContext = EGL14.eglCreateContext(
            eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        eglSurface = EGL14.eglCreateWindowSurface(
            eglDisplay, configs[0], output, intArrayOf(EGL14.EGL_NONE), 0,
        )
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

        program = link(VERTEX, FRAGMENT)
        newInput()

        quad = ByteBuffer.allocateDirect(QUAD.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().put(QUAD)
        quad.position(0)
        attachQuad(program)

        if (overlays.isNotEmpty()) {
            // Texture unit 1, rebound per overlay; the frame has unit 0.
            barProgram = link(BAR_VERTEX, BAR_FRAGMENT)
            GLES20.glGenTextures(overlays.size, overlayTextures, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            overlays.forEachIndexed { i, overlay ->
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTextures[i])
                linearTexture(GLES20.GL_TEXTURE_2D)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, overlay.image, 0)
            }
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glUseProgram(barProgram)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(barProgram, "bar"), 1)
            attachQuad(barProgram)

            // Samples the frame on unit 0.
            backdropProgram = link(BAR_VERTEX, BACKDROP_FRAGMENT)
            GLES20.glUseProgram(backdropProgram)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(backdropProgram, "frame"), 0)
            GLES20.glUniform4f(
                GLES20.glGetUniformLocation(backdropProgram, "display"),
                viewX.toFloat(), (height - viewY - viewHeight).toFloat(), viewWidth.toFloat(), viewHeight.toFloat(),
            )
            GLES20.glUniform2f(
                GLES20.glGetUniformLocation(backdropProgram, "step"), BACKDROP_STEP / viewWidth, BACKDROP_STEP / viewHeight,
            )
            attachQuad(backdropProgram)
        }

        // Texture unit 2.
        cueProgram = link(BAR_VERTEX, CUE_FRAGMENT)
        val cueTextures = IntArray(1)
        GLES20.glGenTextures(1, cueTextures, 0)
        cueTexture = cueTextures[0]
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cueTexture)
        linearTexture(GLES20.GL_TEXTURE_2D)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glUseProgram(cueProgram)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(cueProgram, "cue"), 2)
        attachQuad(cueProgram)
        GLES20.glUseProgram(program)
    }

    /** A released producer, like a decoder, may still hold the old surface and block a new one. */
    fun newInputSurface(): Surface {
        val ready = CountDownLatch(1)
        handler.post {
            newInput()
            ready.countDown()
        }
        try {
            ready.await()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return input!!
    }

    private fun newInput() {
        texture?.let { old ->
            old.release()
            input?.release()
            GLES20.glDeleteTextures(1, intArrayOf(frameTexture), 0)
            haveFrame = false
        }
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        frameTexture = tex[0]
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, frameTexture)
        linearTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        val surfaceTexture = SurfaceTexture(frameTexture)
        surfaceTexture.setDefaultBufferSize(viewWidth, viewHeight)
        surfaceTexture.setOnFrameAvailableListener({ if (texture === it) draw() }, handler)
        texture = surfaceTexture
        input = Surface(surfaceTexture)
    }

    private fun attachQuad(program: Int) {
        val pos = GLES20.glGetAttribLocation(program, "pos")
        GLES20.glEnableVertexAttribArray(pos)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad)
    }

    /** Same size as the original. */
    fun overlay(index: Int, image: Bitmap, backdrop: Boolean = false) {
        handler.post {
            if (texture == null || index !in overlays.indices) return@post
            backdrops[index] = backdrop
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTextures[index])
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, image, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            render(System.nanoTime())
        }
    }

    /** Fades out over [ms]. */
    fun cue(badge: Bitmap, ms: Long = CUE_MS) {
        handler.post {
            if (texture == null) return@post
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, cueTexture)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, badge, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            cueWidth = badge.width
            cueHeight = badge.height
            cueMs = ms
            val showing = cueStartMs != 0L
            cueStartMs = SystemClock.uptimeMillis()
            if (!showing) handler.post(cueFrame)
        }
    }

    /** Drives the fade on a still screen. */
    private val cueFrame = object : Runnable {
        override fun run() {
            if (texture == null || cueStartMs == 0L) return
            render(System.nanoTime())
            if (cueStartMs != 0L) handler.postDelayed(this, CUE_FRAME_MS)
        }
    }

    private fun draw() {
        val t = texture ?: return
        t.updateTexImage()
        t.getTransformMatrix(matrix)
        haveFrame = true
        render(t.timestamp)
    }

    /** The encoder only repeats a few frames, and units go black without frames. */
    private val idleRedraw = object : Runnable {
        override fun run() {
            if (texture == null) return
            // Even before the first frame: black lets the session start.
            if (SystemClock.uptimeMillis() - lastDrawMs >= IDLE_REDRAW_MS) render(System.nanoTime())
            handler.postDelayed(this, IDLE_REDRAW_MS)
        }
    }

    /** Draws only the centre fraction of each frame, for letterboxed sources. 1, 1 for all. */
    fun crop(width: Float, height: Float) {
        handler.post {
            android.opengl.Matrix.setIdentityM(crop, 0)
            android.opengl.Matrix.translateM(crop, 0, (1 - width) / 2, (1 - height) / 2, 0f)
            android.opengl.Matrix.scaleM(crop, 0, width, height, 1f)
        }
    }

    /** The next frame, scaled to [CAPTURE_WIDTH]. */
    fun capture(sink: (Bitmap) -> Unit) {
        handler.post {
            if (texture == null || !haveFrame) return@post
            pendingCapture = sink
            render(System.nanoTime())
        }
    }

    /** The next frame with the bar, before any cue, scaled by [scale]. */
    fun captureScreen(scale: Float, sink: (Bitmap) -> Unit) {
        handler.post {
            if (texture == null || !haveFrame) return@post
            pendingScreen = sink
            screenScale = scale
            render(System.nanoTime())
        }
    }

    private var screenScale = 1f

    /** Flipped: GL rows run bottom to top. */
    private fun readView(scale: Float, area: Rect = display): Bitmap {
        val w = area.width()
        val h = area.height()
        val pixels = ByteBuffer.allocateDirect(w * h * 4)
        GLES20.glReadPixels(area.left, height - area.bottom, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        raw.copyPixelsFromBuffer(pixels)
        val flip = Matrix().apply { setScale(scale, -scale) }
        val upright = Bitmap.createBitmap(raw, 0, 0, w, h, flip, true)
        raw.recycle()
        return upright
    }

    private fun render(timestamp: Long) {
        // The encoder drops frames closer than an interval: snap jitter under half one forward.
        // Must strictly increase across display and clock timestamps.
        val earliest = lastTimestampNs + frameNs
        val timestampNs = when {
            timestamp >= earliest -> timestamp
            earliest - timestamp <= frameNs / 2 -> earliest
            else -> maxOf(timestamp, lastTimestampNs + 1)
        }
        lastTimestampNs = timestampNs
        lastDrawMs = SystemClock.uptimeMillis()
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (haveFrame) {
            // GL's origin is bottom left.
            GLES20.glViewport(viewX, height - viewY - viewHeight, viewWidth, viewHeight)
            android.opengl.Matrix.multiplyMM(drawn, 0, matrix, 0, crop, 0)
            GLES20.glUniformMatrix4fv(
                GLES20.glGetUniformLocation(program, "tex"), 1, false, drawn, 0,
            )
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        if (overlays.isNotEmpty()) {
            overlays.forEachIndexed { i, overlay ->
                val r = overlay.rect
                GLES20.glViewport(r.left, height - r.bottom, r.width(), r.height())
                val backdrop = backdrops[i] && haveFrame
                if (backdrop) {
                    GLES20.glUseProgram(backdropProgram)
                    GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(backdropProgram, "tex"), 1, false, drawn, 0)
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                    GLES20.glEnable(GLES20.GL_BLEND)
                    GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                }
                GLES20.glUseProgram(barProgram)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTextures[i])
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                if (backdrop) GLES20.glDisable(GLES20.GL_BLEND)
            }
            GLES20.glUseProgram(program)
            GLES20.glViewport(viewX, height - viewY - viewHeight, viewWidth, viewHeight)
        }
        pendingScreen?.let {
            it(readView(screenScale, screen))
            pendingScreen = null
        }
        if (cueStartMs != 0L) {
            val elapsed = SystemClock.uptimeMillis() - cueStartMs
            if (elapsed >= cueMs) {
                cueStartMs = 0
            } else {
                val x = viewX + (viewWidth - cueWidth) / 2
                val top = viewY + viewHeight * 3 / 4 - cueHeight / 2
                GLES20.glViewport(x, height - top - cueHeight, cueWidth, cueHeight)
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                GLES20.glUseProgram(cueProgram)
                GLES20.glUniform1f(
                    GLES20.glGetUniformLocation(cueProgram, "alpha"),
                    1f - elapsed.toFloat() / cueMs,
                )
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GLES20.glUseProgram(program)
                GLES20.glDisable(GLES20.GL_BLEND)
                GLES20.glViewport(viewX, height - viewY - viewHeight, viewWidth, viewHeight)
            }
        }
        pendingCapture?.let {
            it(readView(CAPTURE_WIDTH.toFloat() / viewWidth))
            pendingCapture = null
        }
        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, timestampNs)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    fun stop() {
        val done = CountDownLatch(1)
        handler.post {
            texture?.release()
            texture = null
            input?.release()
            EGL14.eglMakeCurrent(
                eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT,
            )
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
            done.countDown()
        }
        try {
            done.await()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        thread.quitSafely()
    }
}
