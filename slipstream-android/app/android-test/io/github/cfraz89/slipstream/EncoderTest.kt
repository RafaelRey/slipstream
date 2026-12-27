package io.github.cfraz89.slipstream

import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** [ScreenStream]'s configure path against the device's own encoders. */
@RunWith(Parameterized::class)
class EncoderTest(private val mime: String, private val width: Int, private val height: Int, private val fps: Int) {
    companion object {
        const val OVERSIZE = 16_384

        @JvmStatic
        @Parameterized.Parameters(name = "{0} {1,number,#}x{2,number,#}@{3}")
        fun cases() = listOf(
            // Issue #1's device.
            arrayOf<Any>(MediaFormat.MIMETYPE_VIDEO_AVC, 800, 480, 60),
            arrayOf<Any>(MediaFormat.MIMETYPE_VIDEO_AVC, 1080, 600, 30),
            arrayOf<Any>(MediaFormat.MIMETYPE_VIDEO_HEVC, 800, 480, 60),
        )
    }

    private val hevc = mime == MediaFormat.MIMETYPE_VIDEO_HEVC
    private val thread = HandlerThread("encoder-test").apply { start() }
    private val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { info -> info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) } }

    @After
    fun quit() {
        thread.quitSafely()
    }

    private class Output : MediaCodec.Callback() {
        val first = CountDownLatch(1)
        @Volatile var error: MediaCodec.CodecException? = null

        override fun onInputBufferAvailable(c: MediaCodec, index: Int) {}
        override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) {}

        override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (info.size > 0) first.countDown()
            try {
                c.releaseOutputBuffer(index, false)
            } catch (ignored: IllegalStateException) {
            }
        }

        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
            error = e
        }
    }

    private fun format() = ScreenStream.format(mime, width, height, fps, ScreenStream.DEFAULT_BITRATE)

    /** Configures [format], draws a frame and waits for the encoder's output. */
    private fun encode(format: MediaFormat) {
        assumeTrue("no $mime encoder", codecs.isNotEmpty())
        val output = Output()
        val codec = ScreenStream.configured(format, mime, width, height, hevc, output, Handler(thread.looper))
        try {
            val input = codec.createInputSurface()
            codec.start()
            input.lockHardwareCanvas().let {
                it.drawColor(Color.MAGENTA)
                input.unlockCanvasAndPost(it)
            }
            assertTrue("no output from ${codec.name}", output.first.await(10, TimeUnit.SECONDS))
            assertNull(output.error)
            input.release()
        } finally {
            try {
                codec.stop()
            } catch (ignored: IllegalStateException) {
            }
            codec.release()
        }
    }

    @Test
    fun encodes() = encode(format())

    /** A frame past every encoder's limits is refused, whatever tuning is dropped. */
    @Test
    fun refusalTriesEveryFallback() {
        assumeTrue("no $mime encoder", codecs.isNotEmpty())
        val refused = format().apply {
            setInteger(MediaFormat.KEY_WIDTH, OVERSIZE)
            setInteger(MediaFormat.KEY_HEIGHT, OVERSIZE)
        }
        val pid = Process.myPid()
        Runtime.getRuntime().exec(arrayOf("logcat", "-c")).waitFor()
        val error = try {
            ScreenStream.configured(refused, mime, width, height, hevc, Output(), Handler(thread.looper)).release()
            null
        } catch (e: IllegalArgumentException) {
            e
        } catch (e: IllegalStateException) {
            e
        }
        assertTrue("configured at ${OVERSIZE}x$OVERSIZE", error != null)
        val log = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "--pid=$pid", "-s", "slipstream"))
            .inputStream.bufferedReader().readText()
        val sized = ScreenStream.encoders(mime, width, height).ifEmpty { listOf(codecs.first().name) }
        for (name in sized) {
            assertTrue("$name's refusal undescribed:\n$log", Regex("$name refused .*; hardware=").containsMatchIn(log))
            for (key in ScreenStream.OPTIONAL_KEYS) {
                assertTrue("$name never tried without $key:\n$log", "$name refused the format; trying without $key" in log)
            }
        }
    }

    @Test
    fun describesEveryEncoder() {
        for (info in codecs) {
            val description = ScreenStream.describe(info, mime, width, height)
            assertTrue(description, description.startsWith("hardware=${info.isHardwareAccelerated} profiles="))
        }
    }
}
