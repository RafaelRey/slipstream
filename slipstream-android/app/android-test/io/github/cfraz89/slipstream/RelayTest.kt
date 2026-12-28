package io.github.cfraz89.slipstream

import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RelayTest {
    /** As [DisplayStills] reads it. */
    @Test
    fun framesReadBackAsRgba() {
        val thread = HandlerThread("relay-test").apply { start() }
        val reader = ImageReader.newInstance(
            SIZE, SIZE, PixelFormat.RGBA_8888, 3,
            HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val landed = CountDownLatch(1)
        reader.setOnImageAvailableListener({ landed.countDown() }, Handler(thread.looper))
        val relay = Relay(reader.surface, SIZE, SIZE, Rect(0, 0, SIZE, SIZE), emptyList(), 60)
        try {
            val input = relay.start()
            val canvas = input.lockHardwareCanvas()
            canvas.drawColor(Color.RED)
            input.unlockCanvasAndPost(canvas)
            assertTrue("no frame", landed.await(5, TimeUnit.SECONDS))
            reader.acquireNextImage().use { assertEquals(PixelFormat.RGBA_8888, it.format) }
        } finally {
            relay.stop()
            reader.close()
            thread.quitSafely()
        }
    }

    private companion object {
        const val SIZE = 64
    }
}
