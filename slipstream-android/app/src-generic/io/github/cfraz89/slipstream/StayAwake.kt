package io.github.cfraz89.slipstream

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import io.github.cfraz89.slipstream.hidden.Hidden

/** A partial wake lock while the head unit has a display. Runs as shell. */
class StayAwake(private val shell: Context) {
    private companion object {
        const val TAG = "slipstream"
    }

    private var wakeLock: PowerManager.WakeLock? = null

    fun start() {
        try {
            wakeLock = powerManager().newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "slipstream:display")
                .also { it.acquire() }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not keep the phone awake", e)
        }
    }

    fun stop() {
        wakeLock?.release()
        wakeLock = null
    }

    /** Attributed to the shell. */
    private fun powerManager(): PowerManager {
        val service = Hidden.binder(Context.POWER_SERVICE, "android.os.IPowerManager")
        val looper = Looper.getMainLooper() ?: Looper.myLooper()
        return Hidden.new(PowerManager::class.java, shell, service, null, looper?.let { Handler(it) })
    }
}
