// Adapted from OpenCfMoto and headunit-revived (AGPL-3.0): decoder/VideoDecoder.kt, aap/AapVideo.kt.
package io.github.cfraz89.slipstream.aa

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer

/** Reassembles Android Auto's H.264 fragments and decodes onto [surface], asked for at the first frame. */
class VideoDecoder(private val surface: () -> Surface?, private val width: Int, private val height: Int) {
    private companion object {
        const val TIMEOUT_US = 10_000L
        /** Fragment flags, including the encrypted bit. */
        const val ONLY = 11
        const val FIRST = 9
        const val MIDDLE = 8
        const val LAST = 10
        const val STALL_MS = 3_000L
    }

    private val assembly = ByteBuffer.allocate(AapMessage.BUFFER_LENGTH * 16)
    private var corrupt = false
    private var codec: MediaCodec? = null
    private var output: Thread? = null
    @Volatile private var running = false
    @Volatile private var lastInputMs = 0L
    private var startNs = 0L

    /** After a lost fragment or a stall. */
    var onNeedKeyframe: (() -> Unit)? = null

    /** False if not video data. */
    fun process(message: AapMessage): Boolean {
        val buf = message.data
        val len = message.size
        when (message.flags.toInt()) {
            ONLY -> {
                corrupt = false
                assembly.clear()
                val start = payloadStart(buf, len) ?: return false
                decode(buf, start, len - start)
            }
            FIRST -> {
                corrupt = false
                assembly.clear()
                val start = payloadStart(buf, len) ?: return false
                assembly.put(buf, start, len - start)
            }
            MIDDLE, LAST -> {
                if (corrupt) return true
                if (assembly.remaining() < len) {
                    AaLog.w("Video fragment overflow; waiting for a keyframe")
                    corrupt = true
                    assembly.clear()
                    onNeedKeyframe?.invoke()
                    return true
                }
                assembly.put(buf, 0, len)
                if (message.flags.toInt() == LAST) {
                    decode(assembly.array(), 0, assembly.position())
                    assembly.clear()
                }
            }
            else -> return false
        }
        return true
    }

    /** Skips type and timestamp (10 bytes) for data, type only (2) for config. */
    private fun payloadStart(buf: ByteArray, len: Int): Int? {
        for (start in intArrayOf(10, 2)) {
            if (len > start + 4 && buf[start].toInt() == 0 && buf[start + 1].toInt() == 0 &&
                (buf[start + 2].toInt() == 1 || (buf[start + 2].toInt() == 0 && buf[start + 3].toInt() == 1))
            ) {
                return start
            }
        }
        return null
    }

    @Synchronized
    private fun decode(buf: ByteArray, offset: Int, size: Int) {
        val types = nalTypes(buf, offset, size)
        if (codec == null && types.none { it == 5 || it == 7 }) return
        val c = codec ?: start() ?: return
        try {
            val index = c.dequeueInputBuffer(TIMEOUT_US * 30)
            if (index < 0) {
                AaLog.w("Decoder input full; frame dropped")
                return
            }
            val input = c.getInputBuffer(index) ?: return
            input.clear()
            val n = minOf(size, input.capacity())
            input.put(buf, offset, n)
            val config = isConfig(buf, offset, size)
            c.queueInputBuffer(
                index, 0, n, (System.nanoTime() - startNs) / 1000,
                if (config) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0,
            )
            // Android Auto sends pictureless units while its screen is still.
            if (types.any { it == 1 || it == 5 }) lastInputMs = SystemClock.elapsedRealtime()
        } catch (e: IllegalStateException) {
            AaLog.e("Decoder input failed", e)
            restart()
        }
    }

    /** NAL unit types in Annex B data. */
    private fun nalTypes(buf: ByteArray, offset: Int, size: Int): List<Int> {
        val types = mutableListOf<Int>()
        val end = offset + size
        var i = offset
        while (i + 3 < end) {
            if (buf[i].toInt() == 0 && buf[i + 1].toInt() == 0 && buf[i + 2].toInt() == 1) {
                types += buf[i + 3].toInt() and 0x1F
                i += 3
            } else {
                i++
            }
        }
        return types
    }

    /** Starts with SPS or PPS. */
    private fun isConfig(buf: ByteArray, offset: Int, size: Int): Boolean {
        val nal = if (size > 4 && buf[offset + 2].toInt() == 1) offset + 3 else offset + 4
        if (nal >= offset + size) return false
        val type = buf[nal].toInt() and 0x1F
        return type == 7 || type == 8
    }

    private fun start(): MediaCodec? {
        val surface = surface()?.takeIf { it.isValid } ?: return null
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
            .sortedBy { if (it.isHardwareAccelerated) 0 else 1 }
            .firstOrNull()?.name
        return try {
            val c = if (name != null) {
                MediaCodec.createByCodecName(name)
            } else {
                MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            }
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
            // The stream doesn't bound reordering, so decoders buffer a dozen frames without this.
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            format.setInteger(MediaFormat.KEY_PRIORITY, 0)
            c.configure(format, surface, null, 0)
            c.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT)
            c.start()
            AaLog.i("Decoding ${width}x$height with ${c.name}")
            codec = c
            startNs = System.nanoTime()
            running = true
            output = Thread(::drain, "slipstream-aa-decoder").apply { start() }
            c
        } catch (e: Exception) {
            AaLog.e("Could not start the decoder", e)
            null
        }
    }

    /** Restarts a decoder that takes input but outputs nothing. */
    private fun drain() {
        val info = MediaCodec.BufferInfo()
        var lastOutputMs = SystemClock.elapsedRealtime()
        while (running) {
            val c = codec ?: break
            try {
                val index = c.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index >= 0) {
                    // On the relay's clock, or the encoder drops it as older than the redraws.
                    c.releaseOutputBuffer(index, System.nanoTime())
                    lastOutputMs = SystemClock.elapsedRealtime()
                }
            } catch (e: IllegalStateException) {
                if (running) AaLog.w("Decoder output failed: ${e.message}")
                break
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastOutputMs > STALL_MS && now - lastInputMs < 1000) {
                AaLog.w("Decoder stalled; restarting")
                Thread { restart() }.start()
                break
            }
        }
    }

    @Synchronized
    private fun restart() {
        stop()
        onNeedKeyframe?.invoke()
    }

    @Synchronized
    fun stop() {
        running = false
        val t = output
        output = null
        if (t != null && t !== Thread.currentThread()) t.join(500)
        codec?.let {
            try {
                it.stop()
            } catch (ignored: IllegalStateException) {
            }
            it.release()
        }
        codec = null
    }
}
