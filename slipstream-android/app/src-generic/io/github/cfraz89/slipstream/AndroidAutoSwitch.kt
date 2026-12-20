package io.github.cfraz89.slipstream

import android.content.Context
import android.os.SystemClock
import io.github.cfraz89.slipstream.aa.AndroidAuto
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Where [suppressing], cuts Android Auto off Bluetooth during a CarPlay connection: its wireless
 * channel to a unit that offers both holds the unit off iAP.
 */
object AndroidAutoSwitch {
    private const val PREF = "android_auto_suppress"
    private const val OP = "BLUETOOTH_CONNECT"
    /** Elapsed realtime, which survives the app restarting. */
    private const val BUSY_AT = "android_auto_busy_at"
    /** Held past the link dropping, which a reset or retry does briefly. */
    private const val LINGER_MS = 60_000L

    private val worker = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var applied: Boolean? = null
    @Volatile private var busy = false
    @Volatile private var busyAt = 0L
    @Volatile private var release: ScheduledFuture<*>? = null

    fun suppressing(context: Context) = Profiles.global(context).getBoolean(PREF, true)

    fun setSuppressing(context: Context, on: Boolean) {
        Profiles.global(context).edit().putBoolean(PREF, on).apply()
        refresh(context)
    }

    fun refresh(context: Context) = update(context, busy)

    /** [busy]: connecting to or connected to a CarPlay unit. */
    fun update(context: Context, busy: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val prefs = Profiles.global(context)
        // Kept, so a restarted app still holds Android Auto off while the unit reconnects.
        if (busyAt == 0L) busyAt = prefs.getLong(BUSY_AT, 0L).takeIf { it <= now } ?: 0L
        if (busy) {
            busyAt = now
            prefs.edit().putLong(BUSY_AT, now).apply()
        }
        this.busy = busy
        if (!AndroidAuto.installed(context)) return
        val lingering = !busy && busyAt != 0L && now - busyAt < LINGER_MS
        if (lingering && release?.isDone != false) {
            val app = context.applicationContext
            release = worker.schedule({ refresh(app) }, LINGER_MS - (now - busyAt), TimeUnit.MILLISECONDS)
        }
        val on = !SlipstreamMode.isOn(context) || !(busy || lingering) || !suppressing(context)
        if (on == applied) return
        applied = on
        worker.execute {
            if (!Shell.setAppOp(AndroidAuto.PACKAGE, OP, on)) applied = null
        }
    }
}
