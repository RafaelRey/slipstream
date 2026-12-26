package io.github.cfraz89.slipstream

import android.content.Context
import android.os.Binder
import io.github.cfraz89.slipstream.aa.AndroidAuto
import java.util.concurrent.Executors

/** Keeps Android Auto off Bluetooth while Slipstream listens, as it takes a device the moment it links. */
object BlockAndroidAutoSwitch {
    private const val PREF = "block_android_auto"
    /** Set while Android Auto may be blocked, which outlives the app. */
    private const val LEFT_BLOCKED = "android_auto_blocked"
    private const val OP = "BLUETOOTH_CONNECT"

    /** The server lifts the block once this dies. */
    private val holder = Binder()
    private val worker = Executors.newSingleThreadExecutor()
    /** By the server now connected. Only on [worker]. */
    private var held = false

    fun isOn(context: Context) = Profiles.global(context).getBoolean(PREF, true)

    fun setOn(context: Context, on: Boolean) {
        Profiles.global(context).edit().putBoolean(PREF, on).apply()
        refresh(context)
    }

    /** Android Auto mode needs it working. */
    fun active(context: Context) = SlipstreamService.running && SlipstreamMode.isOn(context) && isOn(context)

    fun refresh(context: Context) {
        val app = context.applicationContext
        worker.execute { apply(app) }
    }

    /** A new server holds nothing yet. */
    fun serverConnected(context: Context) {
        val app = context.applicationContext
        worker.execute {
            held = false
            // Listening without the service means it's starting.
            if (SlipstreamService.running || !SlipstreamMode.isListening(app)) apply(app)
        }
    }

    private fun apply(context: Context) {
        val prefs = Profiles.global(context)
        if (active(context)) {
            if (held || !AndroidAuto.installed(context)) return
            prefs.edit().putBoolean(LEFT_BLOCKED, true).commit()
            held = Shell.holdAppOp(AndroidAuto.PACKAGE, OP, holder)
        } else if (prefs.getBoolean(LEFT_BLOCKED, false) && Shell.setAppOp(AndroidAuto.PACKAGE, OP, true)) {
            held = false
            prefs.edit().putBoolean(LEFT_BLOCKED, false).apply()
        }
    }
}
