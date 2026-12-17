package io.github.cfraz89.slipstream

import android.content.Context
import io.github.cfraz89.slipstream.aa.AndroidAuto
import java.util.concurrent.Executors

/**
 * Where [suppressing], keeps Android Auto off while connecting to or connected to a CarPlay unit,
 * since its wireless channel to a unit that offers both holds the unit off iAP. In Android Auto mode
 * it stays on: the mode needs its head unit server, which disabling stops.
 */
object AndroidAutoSwitch {
    private const val PREF = "android_auto_suppress"

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var applied: Boolean? = null
    @Volatile private var busy = false

    fun suppressing(context: Context) = Profiles.global(context).getBoolean(PREF, true)

    fun setSuppressing(context: Context, on: Boolean) {
        Profiles.global(context).edit().putBoolean(PREF, on).apply()
        refresh(context)
    }

    fun refresh(context: Context) = update(context, busy)

    /** [busy]: connecting to or connected to a CarPlay unit. */
    fun update(context: Context, busy: Boolean) {
        this.busy = busy
        if (!AndroidAuto.installed(context)) return
        val on = !SlipstreamMode.isOn(context) || !busy || !suppressing(context)
        if (on == applied) return
        applied = on
        worker.execute {
            if (!Shell.setPackageEnabled(AndroidAuto.PACKAGE, on)) applied = null
        }
    }
}
