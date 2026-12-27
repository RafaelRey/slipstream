package io.github.cfraz89.slipstream

import android.content.Context
import android.os.Binder
import android.util.Log
import io.github.cfraz89.slipstream.aa.AndroidAuto
import java.util.concurrent.Executors

/** Keeps Android Auto off Bluetooth while Slipstream listens, as it takes a device the moment it links. */
object BlockAndroidAutoSwitch {
    private const val TAG = "slipstream"
    private const val PREF = "block_android_auto"
    /** The [AndroidAutoBlock] that may be in place, which outlives the app. */
    private const val LEFT_BLOCKED = "android_auto_block"

    /** The server lifts the block once this dies. */
    private val holder = Binder()
    private val worker = Executors.newSingleThreadExecutor()
    /** By the server now connected. Only on [worker]. */
    private var held = false
    /** What the server last allowed; null until asked. */
    @Volatile private var allowed: AndroidAutoBlock? = null

    fun isOn(context: Context) = Profiles.global(context).getBoolean(PREF, false)

    fun setOn(context: Context, on: Boolean) {
        Profiles.global(context).edit().putBoolean(PREF, on).apply()
        refresh(context)
    }

    /** Android Auto mode needs it working. */
    private fun active(context: Context) = SlipstreamService.running && SlipstreamMode.isOn(context) && isOn(context)

    /** Unless the phone is known to refuse it. */
    fun blocking(context: Context) = active(context) && allowed != AndroidAutoBlock.REFUSED

    /** On, but Android won't let the shell block it. Blocks. */
    fun refused(context: Context) =
        isOn(context) && AndroidAuto.enabled(context) && Shell.androidAutoBlock() == AndroidAutoBlock.REFUSED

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
        val left = AndroidAutoBlock.named(Profiles.global(context).getString(LEFT_BLOCKED, null))
        if (!active(context)) {
            if (left != null) unblock(context, left)
        } else if (!held && AndroidAuto.installed(context)) {
            val how = Shell.androidAutoBlock() ?: return
            if (how != allowed) Log.i(TAG, "Android Auto block this phone allows: $how, left $left, enabled ${AndroidAuto.enabled(context)}")
            allowed = how
            if (left != null && left != how && !unblock(context, left)) return
            // Someone else disabled it, so it isn't Slipstream's to enable again.
            if (how == AndroidAutoBlock.REFUSED || (left != how && !AndroidAuto.enabled(context))) return
            keepLeft(context, how)
            val blocked = Shell.blockAndroidAuto(how, holder)
            held = blocked == true
            Log.i(TAG, "Blocking Android Auto by $how: ${blocked ?: "server gone"}; enabled ${AndroidAuto.enabled(context)}")
            if (blocked == false) keepLeft(context, null)
        }
    }

    private fun unblock(context: Context, left: AndroidAutoBlock): Boolean {
        if (!Shell.unblockAndroidAuto(left)) return false
        held = false
        keepLeft(context, null)
        Log.i(TAG, "Unblocked Android Auto by $left; enabled ${AndroidAuto.enabled(context)}")
        return true
    }

    /** For a log bundle. Blocks. */
    fun describe(context: Context): String {
        val app = when {
            !AndroidAuto.installed(context) -> "not installed"
            AndroidAuto.enabled(context) -> "enabled"
            else -> "disabled"
        }
        return "$app, block ${if (isOn(context)) "on" else "off"}, phone allows ${Shell.androidAutoBlock() ?: "unknown"}, " +
            "in place ${Profiles.global(context).getString(LEFT_BLOCKED, null) ?: "none"}"
    }

    /** Written before blocking, in case the app dies meanwhile. */
    private fun keepLeft(context: Context, how: AndroidAutoBlock?) {
        Profiles.global(context).edit().putString(LEFT_BLOCKED, how?.name).commit()
    }
}
