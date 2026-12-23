package io.github.cfraz89.slipstream

import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/** Forwards the PCM16 of [ShellAudio]'s pipe to the native CarPlay session. */
internal class ShellAudioCapture(
    private val handle: Long,
    private val sampleRate: Int,
    private val channels: Int,
) {
    private val lock = Any()
    private var running = false
    private var stream: DataInputStream? = null

    /** Null once started, else why not. */
    fun start(): String? {
        val pipe = Variant.captureAudio(sampleRate, channels) ?: return "The shell server couldn't capture audio"
        val input = DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(pipe))
        stream = input
        synchronized(lock) { running = true }
        thread(name = "slipstream-audio-$handle", isDaemon = true) { forward(input) }
        return null
    }

    fun stop() {
        synchronized(lock) { running = false }
        try {
            stream?.close()
        } catch (ignored: IOException) {
        }
        stream = null
    }

    private fun forward(input: DataInputStream) {
        val samples = ShortArray(sampleRate * channels / 100)
        val bytes = ByteArray(samples.size * 2)
        var total = 0L
        var peak = 0
        try {
            while (true) {
                input.readFully(bytes)
                ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asShortBuffer().get(samples)
                // Under the lock, so nothing is pushed once stop() returns.
                synchronized(lock) {
                    if (!running) return
                    Native.pushAudio(handle, samples, samples.size)
                }
                for (sample in samples) peak = maxOf(peak, kotlin.math.abs(sample.toInt()))
                total += samples.size
                if (total >= sampleRate * channels * 5L) {
                    Log.i("slipstream", "Audio capture active: $total PCM samples, peak=$peak")
                    total = 0
                    peak = 0
                }
            }
        } catch (e: IOException) {
            if (synchronized(lock) { running }) Log.w("slipstream", "Audio capture pipe closed", e)
        }
    }
}
