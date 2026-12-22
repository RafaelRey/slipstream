package io.github.cfraz89.slipstream

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/** Captures eligible media playback and forwards PCM16 samples to the native CarPlay session. */
internal class AudioPlaybackCapture(
    private val context: Context,
    private val handle: Long,
    private val sampleRate: Int,
    private val channels: Int,
    private val onProjectionStopped: () -> Unit,
) {
    companion object {
        private const val TAG = "slipstream"
        private const val VOLUME_STREAM = AudioManager.STREAM_MUSIC
    }

    private val running = AtomicBoolean(false)
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var record: AudioRecord? = null
    private var projection: MediaProjection? = null
    private var projectionCallbackRegistered = false
    private val volumeLock = Any()
    private val localMuteAttempted = AtomicBoolean(false)
    private var savedVolume: Int? = null

    fun start(resultCode: Int, resultData: Intent): String? {
        if (resultCode != Activity.RESULT_OK) return "Audio capture permission denied"

        return try {
            val manager = context.getSystemService(MediaProjectionManager::class.java)
            val projection = manager.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("MediaProjection could not be created")
            this.projection = projection
            val channelMask = when (channels) {
                1 -> AudioFormat.CHANNEL_IN_MONO
                2 -> AudioFormat.CHANNEL_IN_STEREO
                else -> throw IllegalArgumentException("Unsupported media audio channel count: $channels")
            }
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .build()
            val minimum = AudioRecord.getMinBufferSize(
                sampleRate,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minimum <= 0) throw IllegalStateException("No PCM16 capture buffer for ${sampleRate}Hz")
            val bufferBytes = maxOf(minimum * 2, sampleRate * channels * 2 / 5)
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .build()
            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setAudioPlaybackCaptureConfig(config)
                .build()
            this.record = record
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                this.record = null
                record.release()
                throw IllegalStateException("Could not initialize media playback capture")
            }

            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                this.record = null
                record.release()
                throw IllegalStateException("Media playback capture did not start")
            }

            running.set(true)
            projection.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
            projectionCallbackRegistered = true
            Thread(::capture, "slipstream-audio-$handle").apply {
                isDaemon = true
                start()
            }
            null
        } catch (e: SecurityException) {
            Log.w(TAG, "Media playback capture permission failed", e)
            stop()
            e.message ?: "Media playback capture permission failed"
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Media playback capture configuration failed", e)
            stop()
            e.message ?: "Unsupported media playback capture format"
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Media playback capture could not start", e)
            stop()
            e.message ?: "Media playback capture could not start"
        }
    }

    fun stop() {
        stop(stopProjection = true)
    }

    private fun stop(stopProjection: Boolean) {
        if (!running.getAndSet(false) && record == null && projection == null) return

        val activeRecord = record
        record = null
        if (activeRecord != null) {
            try {
                activeRecord.stop()
            } catch (_: IllegalStateException) {
            }
            activeRecord.release()
        }

        val activeProjection = projection
        projection = null
        if (activeProjection != null) {
            if (projectionCallbackRegistered) {
                activeProjection.unregisterCallback(projectionCallback)
                projectionCallbackRegistered = false
            }
            if (stopProjection) activeProjection.stop()
        }

        restorePhoneVolume()
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection ended")
            stop(stopProjection = false)
            onProjectionStopped()
        }
    }

    private fun capture() {
        val activeRecord = record ?: return
        val samples = ShortArray(maxOf(sampleRate * channels / 100, 256))
        var sentSamples = 0L
        var peak = 0
        var silentSamplesAfterMute = 0L
        while (running.get()) {
            when (val count = activeRecord.read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)) {
                in 1..Int.MAX_VALUE -> {
                    Native.pushAudio(handle, samples, count)
                    sentSamples += count
                    for (i in 0 until count) peak = maxOf(peak, kotlin.math.abs(samples[i].toInt()))
                    if (peak > 0 && localMuteAttempted.compareAndSet(false, true)) mutePhoneVolume()
                    if (savedVolume != null && audioManager.isMusicActive) {
                        if (peak == 0) {
                            silentSamplesAfterMute += count
                            if (silentSamplesAfterMute >= sampleRate * channels * 2L) {
                                Log.w(TAG, "Capture went silent after muting local playback; restoring phone volume")
                                restorePhoneVolume()
                            }
                        } else {
                            silentSamplesAfterMute = 0
                        }
                    }
                    if (sentSamples >= sampleRate * channels * 5L) {
                        Log.i(TAG, "Media playback capture active: $sentSamples PCM samples, peak=$peak")
                        sentSamples = 0
                        peak = 0
                    }
                }
                AudioRecord.ERROR_DEAD_OBJECT -> {
                    Log.w(TAG, "Media playback capture device was lost")
                    break
                }
                AudioRecord.ERROR_INVALID_OPERATION,
                AudioRecord.ERROR_BAD_VALUE,
                AudioRecord.ERROR -> {
                    Log.w(TAG, "Media playback capture read failed: $count")
                    break
                }
                else -> {}
            }
        }
        stop()
    }

    private fun mutePhoneVolume() {
        synchronized(volumeLock) {
            if (savedVolume != null) return
            savedVolume = audioManager.getStreamVolume(VOLUME_STREAM)
            try {
                audioManager.setStreamVolume(VOLUME_STREAM, 0, 0)
                Log.i(TAG, "Muted local media playback while CarPlay audio is active")
            } catch (e: SecurityException) {
                savedVolume = null
                Log.w(TAG, "Could not mute local media playback", e)
            }
        }
    }

    private fun restorePhoneVolume() {
        synchronized(volumeLock) {
            val volume = savedVolume ?: return
            savedVolume = null
            try {
                audioManager.setStreamVolume(VOLUME_STREAM, volume, 0)
            } catch (e: SecurityException) {
                Log.w(TAG, "Could not restore the phone's media volume", e)
            }
        }
    }
}
