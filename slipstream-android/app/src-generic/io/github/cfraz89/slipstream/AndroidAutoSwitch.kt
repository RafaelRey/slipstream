package io.github.cfraz89.slipstream

import android.content.Context
import android.os.SystemClock
import io.github.cfraz89.slipstream.aa.AndroidAuto
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Cuts Android Auto off Bluetooth during a CarPlay connection to a unit that [Devices.suppressesAndroidAuto]:
 * its wireless channel to a unit that offers both holds the unit off iAP.
 */
object AndroidAutoSwitch {
    private const val OP = "BLUETOOTH_CONNECT"
    /** Elapsed realtime, which survives the app restarting. */
    private const val BUSY_AT = "android_auto_busy_at"
    private const val BUSY_UNIT = "android_auto_busy_unit"
    /** Held past the link dropping, which a reset or retry does briefly. */
    private const val LINGER_MS = 60_000L

    private val worker = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var applied: Boolean? = null
    @Volatile private var busyUnit: String? = null
    @Volatile private var busyAt = 0L
    /** The last [busyUnit], held through the linger. */
    @Volatile private var lastUnit: String? = null
    @Volatile private var release: ScheduledFuture<*>? = null

    fun refresh(context: Context) = update(context, busyUnit)

    /** [unit]: connecting to or connected to it over CarPlay; null when neither. */
    fun update(context: Context, unit: String?) {
        val now = SystemClock.elapsedRealtime()
        val prefs = Profiles.global(context)
        // Kept, so a restarted app still holds Android Auto off while the unit reconnects.
        if (busyAt == 0L) {
            busyAt = prefs.getLong(BUSY_AT, 0L).takeIf { it <= now } ?: 0L
            lastUnit = prefs.getString(BUSY_UNIT, null)
        }
        if (unit != null) {
            busyAt = now
            lastUnit = unit
            prefs.edit().putLong(BUSY_AT, now).putString(BUSY_UNIT, unit).apply()
        }
        busyUnit = unit
        val busy = unit != null
        if (!AndroidAuto.installed(context)) return
        val lingering = !busy && busyAt != 0L && now - busyAt < LINGER_MS
        if (lingering && release?.isDone != false) {
            val app = context.applicationContext
            release = worker.schedule({ refresh(app) }, LINGER_MS - (now - busyAt), TimeUnit.MILLISECONDS)
        }
        val on = !SlipstreamMode.isOn(context) || !(busy || lingering) || !Devices.suppressesAndroidAuto(context, lastUnit)
        if (on == applied) return
        applied = on
        worker.execute {
            if (!Shell.setAppOp(AndroidAuto.PACKAGE, OP, on)) applied = null
        }
    }
}
