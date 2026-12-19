package io.github.cfraz89.slipstream

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel as PL
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Encodes the [Variant]'s display for the core. */
class ScreenStream(
    private val context: Context,
    private val session: Long,
    private val onError: Runnable,
) {
    companion object {
        @Volatile var current: ScreenStream? = null
            private set

        private const val TAG = "slipstream"
        /** Every unit's at scale 1; reported physical sizes are too often wrong to go by. */
        const val DENSITY = 220
        const val REPEAT_FRAME_US = 100_000L
        const val DEFAULT_BITRATE = 8_000_000
        const val QP_MIN = 26
        /** Matches what the Linux build sends the CFMOTO. */
        const val HEVC_BITRATE = 3_000_000
        const val STALL_MS = 10_000L
        const val WATCHDOG_INTERVAL_MS = 2_000L
        const val FIRST_PREVIEW_MS = 6_000L
        const val PREVIEW_INTERVAL_MS = 60_000L
        /** Fractions of the view's height. */
        const val CUE_FRACTION = 0.14f
        const val LABEL_FRACTION = 0.09f
        const val FLASH_MS = 1200L
        /** So a quick tap still shows. */
        const val BAR_LIT_MS = 150L
        const val BAR_REFRESH_MS = 10_000L
        const val TASKBAR_REFRESH_MS = 1_000L
        const val TASKBAR_TAPPED_MS = 300L
        /** Encoder buffers saved from each session's start: the config and ~6 s. */
        const val SAMPLE_BUFFERS = 60
        const val KEPT_SAMPLES = 6
        const val SAMPLE_PREFIX = "stream-"

        /** The session's stream is on a software encoder because the hardware ones refused it. */
        var softwareFallback by mutableStateOf(false)
            private set

        /** Percent of the automatic density. */
        const val KEY_SCALE = "scale"
        /** Legacy absolute density, overridden by [KEY_SCALE]. */
        const val KEY_DENSITY = "density"

        /** [address]'s [KEY_SCALE], ignoring the legacy density. */
        fun scale(context: Context, address: String? = UnitSettings.current(context)): Int =
            UnitSettings.get(context, address, KEY_SCALE, "").toIntOrNull() ?: 100

        /** [scale] overrides [address]'s setting. */
        fun density(context: Context, address: String? = UnitSettings.current(context), scale: Int? = null): Int {
            (scale ?: UnitSettings.get(context, address, KEY_SCALE, "").toIntOrNull())?.let { return DENSITY * it / 100 }
            return UnitSettings.get(context, address, KEY_DENSITY, "").toIntOrNull() ?: DENSITY
        }

        /**
         * HEVC Main VBR, or H.264 Constrained Baseline CBR. Phone encoders default to High, which
         * head units stop reading.
         */
        fun applyProfile(
            format: MediaFormat, caps: MediaCodecInfo.CodecCapabilities, hevc: Boolean,
        ) {
            val wanted = if (hevc) {
                listOf(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
            } else {
                listOf(
                    MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedBaseline,
                    MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline,
                )
            }
            wanted.firstOrNull { profile -> caps.profileLevels.any { it.profile == profile } }?.let { profile ->
                format.setInteger(MediaFormat.KEY_PROFILE, profile)
                // OMX encoders refuse a profile without a level.
                val most = caps.profileLevels.filter { it.profile == profile }.maxOf { it.level }
                val needed = level(
                    hevc, format.getInteger(MediaFormat.KEY_WIDTH), format.getInteger(MediaFormat.KEY_HEIGHT),
                    format.getInteger(MediaFormat.KEY_FRAME_RATE), format.getInteger(MediaFormat.KEY_BIT_RATE),
                )
                format.setInteger(MediaFormat.KEY_LEVEL, minOf(needed, most))
            }
            val mode = if (hevc) {
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            } else {
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
            }
            if (caps.encoderCapabilities?.isBitrateModeSupported(mode) == true) {
                format.setInteger(MediaFormat.KEY_BITRATE_MODE, mode)
            }
        }

        /** The lowest level whose limits fit; head units may not read higher. */
        fun level(hevc: Boolean, width: Int, height: Int, fps: Int, bitrate: Int): Int {
            val (size, levels) = if (hevc) {
                width.toLong() * height to HEVC_LEVELS
            } else {
                ((width + 15) / 16).toLong() * ((height + 15) / 16) to AVC_LEVELS
            }
            val kbps = bitrate / 1000
            return (levels.firstOrNull { size <= it.frame && size * fps <= it.rate && kbps <= it.kbps } ?: levels.last()).level
        }

        /** [frame] and [rate] in macroblocks for H.264, luma samples for HEVC. */
        private class Level(val level: Int, val frame: Long, val rate: Long, val kbps: Int)

        /** Baseline bitrates. */
        private val AVC_LEVELS = listOf(
            Level(PL.AVCLevel1, 99, 1_485, 64), Level(PL.AVCLevel11, 396, 3_000, 192),
            Level(PL.AVCLevel12, 396, 6_000, 384), Level(PL.AVCLevel13, 396, 11_880, 768),
            Level(PL.AVCLevel2, 396, 11_880, 2_000), Level(PL.AVCLevel21, 792, 19_800, 4_000),
            Level(PL.AVCLevel22, 1_620, 20_250, 4_000), Level(PL.AVCLevel3, 1_620, 40_500, 10_000),
            Level(PL.AVCLevel31, 3_600, 108_000, 14_000), Level(PL.AVCLevel32, 5_120, 216_000, 20_000),
            Level(PL.AVCLevel4, 8_192, 245_760, 20_000), Level(PL.AVCLevel41, 8_192, 245_760, 50_000),
            Level(PL.AVCLevel42, 8_704, 522_240, 50_000), Level(PL.AVCLevel5, 22_080, 589_824, 135_000),
            Level(PL.AVCLevel51, 36_864, 983_040, 240_000), Level(PL.AVCLevel52, 36_864, 2_073_600, 240_000),
        )

        /** Main tier. */
        private val HEVC_LEVELS = listOf(
            Level(PL.HEVCMainTierLevel1, 36_864, 552_960, 128),
            Level(PL.HEVCMainTierLevel2, 122_880, 3_686_400, 1_500),
            Level(PL.HEVCMainTierLevel21, 245_760, 7_372_800, 3_000),
            Level(PL.HEVCMainTierLevel3, 552_960, 16_588_800, 6_000),
            Level(PL.HEVCMainTierLevel31, 983_040, 33_177_600, 10_000),
            Level(PL.HEVCMainTierLevel4, 2_228_224, 66_846_720, 12_000),
            Level(PL.HEVCMainTierLevel41, 2_228_224, 133_693_440, 20_000),
            Level(PL.HEVCMainTierLevel5, 8_912_896, 267_386_880, 25_000),
            Level(PL.HEVCMainTierLevel51, 8_912_896, 534_773_760, 40_000),
            Level(PL.HEVCMainTierLevel52, 8_912_896, 1_069_547_520, 60_000),
        )

        /** Some encoders reject sizes that aren't 16-aligned, like 1080x600. Hardware first. */
        fun encoders(mime: String, width: Int, height: Int): List<String> {
            val sized = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                info.isEncoder && info.supportedTypes.any { type ->
                    type.equals(mime, ignoreCase = true) &&
                        info.getCapabilitiesForType(type).videoCapabilities?.isSizeSupported(width, height) == true
                }
            }
            if (sized.isEmpty()) Log.w(TAG, "No $mime encoder claims ${width}x$height")
            return sized.sortedBy { if (it.isHardwareAccelerated) 0 else 1 }.map { it.name }
        }

        /** Tuning some encoders refuse; the profile head units need stays. */
        private val OPTIONAL_KEYS = listOf(
            MediaFormat.KEY_VIDEO_QP_I_MIN, MediaFormat.KEY_VIDEO_QP_P_MIN, MediaFormat.KEY_MAX_FPS_TO_ENCODER,
            MediaFormat.KEY_PRIORITY, MediaFormat.KEY_BITRATE_MODE,
        )
    }

    private val thread = HandlerThread("slipstream-encoder")
    @Volatile private var codec: MediaCodec? = null
    private var closeDisplay: Runnable? = null
    private var relay: Relay? = null
    /** Off the encoder thread, which it watches. */
    private val watchdogHandler = Handler(Looper.getMainLooper())
    @Volatile private var lastOutput = 0L
    private var backCue: Bitmap? = null
    private var selectCue: Bitmap? = null
    private var sampled = 0
    private var sample: FileOutputStream? = null

    /**
     * Configured with as much of [format]'s tuning as an encoder takes: on a refusal, drops
     * [OPTIONAL_KEYS] one at a time, then moves to the next encoder.
     */
    private fun configured(format: MediaFormat, mime: String, width: Int, height: Int, hevc: Boolean): MediaCodec {
        val names = encoders(mime, width, height).ifEmpty { listOf(null) }
        var failure: RuntimeException? = null
        val refused = mutableListOf<String>()
        fun chose(c: MediaCodec): MediaCodec {
            val hardware = c.codecInfo.isHardwareAccelerated
            softwareFallback = !hardware && refused.isNotEmpty()
            Variant.reportContext(
                "encoder", mapOf("name" to c.name, "hardware" to hardware, "refused" to refused.joinToString().ifEmpty { null }),
            )
            return c
        }
        for (name in names) {
            val tried = MediaFormat(format)
            var dropped = 0
            while (true) {
                val c = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createEncoderByType(mime)
                if (dropped == 0) applyProfile(tried, c.codecInfo.getCapabilitiesForType(mime), hevc)
                try {
                    c.setCallback(callback, Handler(thread.looper))
                    c.configure(tried, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    if (dropped > 0) Log.w(TAG, "${c.name} configured without ${OPTIONAL_KEYS.take(dropped)}")
                    return chose(c)
                } catch (e: IllegalStateException) {
                    failure = e
                } catch (e: IllegalArgumentException) {
                    failure = e
                }
                val refuser = c.name
                if (dropped == 0) {
                    val error = (failure as? MediaCodec.CodecException)
                        ?.let { "${it.diagnosticInfo} (${it.errorCode})" } ?: failure?.message
                    Log.w(TAG, "$refuser refused $tried: $error; ${describe(c.codecInfo, mime, width, height)}")
                    if (c.codecInfo.isHardwareAccelerated) refused += refuser
                }
                c.release()
                val key = OPTIONAL_KEYS.getOrNull(dropped++) ?: break
                Log.w(TAG, "$refuser refused the format; trying without $key")
                tried.removeKey(key)
            }
        }
        throw failure!!
    }

    /** What [info] claims to support, for diagnosing a refusal. */
    private fun describe(info: MediaCodecInfo, mime: String, width: Int, height: Int): String {
        val caps = info.getCapabilitiesForType(mime)
        val video = caps.videoCapabilities
        val encoder = caps.encoderCapabilities
        val modes = mapOf(
            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CQ to "CQ",
            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR to "VBR",
            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR to "CBR",
            MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR_FD to "CBR_FD",
        ).filterKeys { encoder?.isBitrateModeSupported(it) == true }.values
        val rates = try {
            "${video?.getSupportedFrameRatesFor(width, height)}, achievable ${video?.getAchievableFrameRatesFor(width, height)}"
        } catch (e: IllegalArgumentException) {
            "size unsupported"
        }
        return "hardware=${info.isHardwareAccelerated} " +
            "profiles=${caps.profileLevels.joinToString { "%x/%x".format(it.profile, it.level) }} " +
            "modes=$modes widths=${video?.supportedWidths} heights=${video?.supportedHeights} " +
            "align=${video?.widthAlignment}x${video?.heightAlignment} bitrates=${video?.bitrateRange} " +
            "fps@${width}x$height=$rates colors=${caps.colorFormats.joinToString { "%x".format(it) }}"
    }

    /** The display and the system bar share the view rectangle of the panel as [layout] splits it. */
    fun start(width: Int, height: Int, fps: Int, layout: SystemBar.Layout, hevc: Boolean) {
        val density = density(context)
        val viewX = layout.display.left
        val viewY = layout.display.top
        val viewWidth = layout.display.width()
        val viewHeight = layout.display.height()

        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val format = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
            )
            setInteger(
                MediaFormat.KEY_BIT_RATE, intSetting("bitrate", if (hevc) HEVC_BITRATE else DEFAULT_BITRATE),
            )
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
            // The accessory requests keyframes; at ~250 KB each, frequent ones swamp the link.
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            // A still screen still has to answer keyframe requests.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, REPEAT_FRAME_US)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            // Caps a frame's size, whose bursts back up the link.
            setInteger(MediaFormat.KEY_VIDEO_QP_I_MIN, QP_MIN)
            setInteger(MediaFormat.KEY_VIDEO_QP_P_MIN, QP_MIN)
        }

        thread.start()
        val c = configured(format, mime, width, height, hevc)
        codec = c
        Log.i(
            TAG,
            "Encoding ${width}x$height@$fps with ${c.name}; display ${viewWidth}x$viewHeight at " +
                "($viewX,$viewY), ${density}dpi",
        )
        val input = c.createInputSurface()
        c.start()

        // The relay also keeps a still screen sending.
        val bar = layout.bar
        val taskbar = layout.taskbar
        val overlays = listOfNotNull(
            bar?.let { Relay.Overlay(it.rect, SystemBar.render(it, SystemBar.parts(context), SystemBar.status(context))) },
            taskbar?.let { Relay.Overlay(it.rect, Taskbar.render(context, it, emptyList(), null)) },
        )
        val r = Relay(input, width, height, layout.display, overlays, fps)
        relay = r
        this.bar = bar
        this.taskbar = taskbar
        taskbarIndex = if (bar == null) 0 else 1
        r.start()
        if (bar != null) watchdogHandler.post(refreshBar)
        if (taskbar != null) watchdogHandler.post(refreshTaskbar)
        val cueSize = (viewHeight * CUE_FRACTION).roundToInt()
        backCue = Cues.back(cueSize)
        selectCue = Cues.select(cueSize)
        labelHeight = (viewHeight * LABEL_FRACTION).roundToInt()
        reopen = {
            closeDisplay?.run()
            closeDisplay = null
            r.crop(1f, 1f)
            // A fresh surface: Android Auto's decoder may still hold the last one.
            // Fresh, for a scale changed since.
            val now = density(context)
            closeDisplay = Variant.openDisplay(context, viewWidth, viewHeight, now, r.newInputSurface())
        }
        // Set before opening: Android Auto crops through it on connect.
        current = this
        reopen?.invoke()
        lastOutput = SystemClock.uptimeMillis()
        watchdogHandler.postDelayed(watchdog, WATCHDOG_INTERVAL_MS)
        watchdogHandler.postDelayed(preview, FIRST_PREVIEW_MS)
    }

    private var reopen: (() -> Unit)? = null

    /** Reopens the display, e.g. after a mode change. Async. */
    fun reopen() {
        Handler(thread.looper).post { reopen?.invoke() }
    }

    fun newInputSurface(): Surface? = relay?.newInputSurface()

    fun crop(width: Float, height: Float) {
        relay?.crop(width, height)
    }

    /** Badges the picture for switchgear back and select; see [Cues]. */
    fun cue(back: Boolean) {
        val badge = (if (back) backCue else selectCue) ?: return
        relay?.cue(badge)
    }

    private var labelHeight = 0
    private var bar: SystemBar.Bar? = null
    private var barLitAt = 0L
    /** Main thread. */
    private var barPressed = SystemBar.NONE
    private var barStatus: SystemBar.Status? = null

    private fun drawBar() {
        val bar = bar ?: return
        val status = barStatus ?: SystemBar.status(context).also { barStatus = it }
        relay?.overlay(0, SystemBar.render(bar, SystemBar.parts(context), status, barPressed))
    }

    private var taskbar: SystemBar.Bar? = null
    private var taskbarIndex = 0
    /** In cell order. */
    @Volatile private var taskbarApps = emptyList<String>()
    private var taskbarActive: String? = null
    private var taskbarPressed = Taskbar.NONE
    private var taskbarLitAt = 0L

    private fun drawTaskbar() {
        val taskbar = taskbar ?: return
        val clear = Taskbar.seeThrough(taskbar, taskbarActive, context.packageName)
        relay?.overlay(taskbarIndex, Taskbar.render(context, taskbar, taskbarApps, taskbarActive, taskbarPressed, clear), clear)
    }

    /** Apps open and close without telling us. */
    private val refreshTaskbar = object : Runnable {
        override fun run() {
            val taskbar = taskbar ?: return
            val recent = Variant.recentApps()
            val apps = Taskbar.arrange(taskbarApps, Variant.pinnedApps(context), recent, Taskbar.capacity(taskbar))
            val active = Variant.topPackage()
            if (apps != taskbarApps || active != taskbarActive) {
                taskbarApps = apps
                taskbarActive = active
                drawTaskbar()
            }
            watchdogHandler.postDelayed(this, TASKBAR_REFRESH_MS)
        }
    }

    private val unlightTaskbar = Runnable {
        taskbarPressed = Taskbar.NONE
        drawTaskbar()
    }

    /** Held for [BAR_LIT_MS] so a quick tap shows. */
    fun showTaskbar(cell: Int) {
        watchdogHandler.post {
            if (taskbar == null) return@post
            watchdogHandler.removeCallbacks(unlightTaskbar)
            if (cell == Taskbar.NONE) {
                val left = BAR_LIT_MS - (SystemClock.uptimeMillis() - taskbarLitAt)
                watchdogHandler.postDelayed(unlightTaskbar, maxOf(0L, left))
                return@post
            }
            taskbarLitAt = SystemClock.uptimeMillis()
            taskbarPressed = cell
            drawTaskbar()
        }
    }

    fun tapTaskbar(cell: Int) {
        if (cell == Taskbar.ALL_APPS) {
            Thread({ Variant.allApps() }, "slipstream-all-apps").start()
        } else {
            taskbarApps.getOrNull(cell - 1)?.let { Variant.switchTo(context, it) }
        }
        // Shows the switch without waiting for the next poll.
        watchdogHandler.removeCallbacks(refreshTaskbar)
        watchdogHandler.postDelayed(refreshTaskbar, TASKBAR_TAPPED_MS)
    }

    private val unlightBar = Runnable {
        barPressed = SystemBar.NONE
        drawBar()
    }

    /** Temperature is read off the main thread. */
    private val refreshBar = object : Runnable {
        override fun run() {
            barStatus = SystemBar.status(context)
            drawBar()
            if (SystemBar.Part.TEMPERATURE in SystemBar.parts(context)) {
                Thread({
                    SystemBar.refreshTemperature(context)
                    watchdogHandler.post {
                        barStatus = SystemBar.status(context)
                        drawBar()
                    }
                }, "slipstream-temperature").start()
            }
            watchdogHandler.postDelayed(this, BAR_REFRESH_MS)
        }
    }

    fun redrawBar() {
        watchdogHandler.post(refreshBar.also { watchdogHandler.removeCallbacks(it) })
    }

    /** Held for [BAR_LIT_MS] so a quick tap shows. */
    fun showBar(button: Int) {
        watchdogHandler.post {
            if (bar == null) return@post
            watchdogHandler.removeCallbacks(unlightBar)
            if (button == SystemBar.NONE) {
                val left = BAR_LIT_MS - (SystemClock.uptimeMillis() - barLitAt)
                watchdogHandler.postDelayed(unlightBar, maxOf(0L, left))
                return@post
            }
            barLitAt = SystemClock.uptimeMillis()
            barPressed = button
            drawBar()
        }
    }

    fun flash(text: String) {
        if (labelHeight == 0) return
        relay?.cue(Cues.label(text, labelHeight), FLASH_MS)
    }

    /** Thumbnails for the on-connect picker. */
    private val preview = object : Runnable {
        override fun run() {
            val r = relay ?: return
            val app = Choices.current(context)
            r.capture { Previews.save(context, app, it) }
            watchdogHandler.postDelayed(this, PREVIEW_INTERVAL_MS)
        }
    }

    private fun intSetting(key: String, fallback: Int): Int =
        Variant.setting(context, key, fallback.toString()).toIntOrNull() ?: fallback

    /** The relay redraws a still screen twice a second, so silence means the pipeline is wedged. */
    private val watchdog = object : Runnable {
        override fun run() {
            val silent = SystemClock.uptimeMillis() - lastOutput
            if (silent >= STALL_MS) {
                Log.w(TAG, "No frames from the encoder for ${silent}ms; ending the session")
                onError.run()
                return
            }
            watchdogHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    /** The view and bar as the head unit shows them, scaled by [scale]. On the relay's thread. */
    fun captureScreen(scale: Float, sink: (Bitmap) -> Unit) {
        relay?.captureScreen(scale, sink)
    }

    fun requestKeyframe() {
        val c = codec ?: return
        try {
            c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (ignored: IllegalStateException) {
        }
    }

    fun stop() {
        if (current === this) current = null
        watchdogHandler.removeCallbacks(watchdog)
        watchdogHandler.removeCallbacks(preview)
        watchdogHandler.removeCallbacks(unlightBar)
        watchdogHandler.removeCallbacks(refreshBar)
        watchdogHandler.removeCallbacks(refreshTaskbar)
        watchdogHandler.removeCallbacks(unlightTaskbar)
        reopen = null
        closeDisplay?.run()
        closeDisplay = null
        relay?.stop()
        relay = null
        val c = codec
        codec = null
        if (c != null) {
            try {
                c.stop()
            } catch (ignored: IllegalStateException) {
            }
            c.release()
        }
        thread.quitSafely()
    }

    /** Saves the stream's start as a playable file beside the log, for debugging black screens. */
    private fun sample(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        try {
            var out = sample
            if (out == null) {
                val dir = context.getExternalFilesDir(null)
                if (dir == null) {
                    sampled = SAMPLE_BUFFERS
                    return
                }
                val name = SAMPLE_PREFIX + SimpleDateFormat("HHmmss", Locale.ROOT).format(Date()) +
                    if (codec?.name?.contains("hevc") == true) ".hevc" else ".h264"
                val old = dir.listFiles { _, n -> n.startsWith(SAMPLE_PREFIX) }
                if (old != null && old.size >= KEPT_SAMPLES) {
                    old.sortBy { it.lastModified() }
                    for (i in 0..old.size - KEPT_SAMPLES) old[i].delete()
                }
                out = FileOutputStream(File(dir, name))
                sample = out
            }
            val bytes = ByteArray(info.size)
            buffer.position(info.offset)
            buffer.get(bytes)
            out.write(bytes)
            if (++sampled == SAMPLE_BUFFERS) out.close()
        } catch (e: IOException) {
            Log.w(TAG, "No stream sample", e)
            sampled = SAMPLE_BUFFERS
        }
    }

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(c: MediaCodec, index: Int) {}

        override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (c !== codec) return
            lastOutput = SystemClock.uptimeMillis()
            try {
                val keyframe = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                if (keyframe) Log.i(TAG, "Keyframe of ${info.size} bytes")
                if (info.size > 0 && sampled < SAMPLE_BUFFERS) {
                    c.getOutputBuffer(index)?.let { sample(it, info) }
                }
                if (info.size > 0) {
                    c.getOutputBuffer(index)?.let {
                        Native.pushFrame(
                            session, it, info.offset, info.size, keyframe,
                            info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0,
                        )
                    }
                }
                c.releaseOutputBuffer(index, false)
            } catch (ignored: IllegalStateException) {
            }
        }

        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
            Log.e(TAG, "Encoder error", e)
            onError.run()
        }

        override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) {
            Log.i(TAG, "Encoder output $format")
        }
    }
}
