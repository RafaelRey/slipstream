package io.github.cfraz89.slipstream

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import java.io.IOException
import kotlin.concurrent.thread

/**
 * The phone's audio output, captured as shell and streamed into a pipe as PCM16. While it
 * records, Android plays nothing on the phone. Ends when the reader closes the pipe.
 */
object ShellAudio {
    private const val TAG = "slipstream"
    private const val SHELL = "com.android.shell"

    /** Bumped for each capture, which ends the one before. */
    @Volatile private var generation = 0

    @SuppressLint("MissingPermission") // Shell holds RECORD_AUDIO and CAPTURE_AUDIO_OUTPUT.
    @Synchronized
    fun capture(context: Context, sampleRate: Int, channels: Int): ParcelFileDescriptor? {
        val mine = ++generation
        val mask = if (channels == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
        val shell = object : ContextWrapper(context) {
            override fun getPackageName() = SHELL
            override fun getOpPackageName() = SHELL
            override fun getAttributionSource() =
                AttributionSource.Builder(Process.myUid()).setPackageName(SHELL).build()
        }
        var record: AudioRecord? = null
        return try {
            val minimum = AudioRecord.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
            check(minimum > 0) { "No capture buffer for $sampleRate Hz" }
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(mask)
                .build()
            val opened = AudioRecord.Builder()
                .setContext(shell)
                .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minimum * 2, sampleRate * channels * 2 / 5))
                .build()
            record = opened
            opened.startRecording()
            check(opened.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Recording didn't start" }
            val (read, write) = ParcelFileDescriptor.createPipe()
            thread(name = "slipstream-audio", isDaemon = true) {
                pump(opened, write, sampleRate * channels / 100 * 2, mine)
            }
            Log.i(TAG, "Capturing the phone's audio output")
            read
        } catch (e: IOException) {
            failed(record, e)
        } catch (e: RuntimeException) {
            failed(record, e)
        }
    }

    private fun failed(record: AudioRecord?, e: Exception): ParcelFileDescriptor? {
        Log.w(TAG, "Couldn't capture the phone's audio output", e)
        record?.release()
        return null
    }

    private fun pump(record: AudioRecord, write: ParcelFileDescriptor, chunk: Int, mine: Int) {
        val bytes = ByteArray(chunk)
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                while (generation == mine) {
                    val count = record.read(bytes, 0, bytes.size)
                    if (count < 0) {
                        Log.w(TAG, "Audio output capture failed: $count")
                        break
                    }
                    out.write(bytes, 0, count)
                }
            }
        } catch (ignored: IOException) {
            // The reader closed the pipe.
        } finally {
            record.release()
            Log.i(TAG, "Audio output capture ended")
        }
    }
}
