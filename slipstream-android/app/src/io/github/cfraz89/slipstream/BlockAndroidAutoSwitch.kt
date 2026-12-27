package io.github.cfraz89.slipstream

import android.content.Context
import android.os.Binder
import io.github.cfraz89.slipstream.aa.AndroidAuto
import java.util.concurrent.Executors

/** Keeps Android Auto off Bluetooth while Slipstream listens, as it takes a device the moment it links. */
object BlockAndroidAutoSwitch {
    private const val PREF = "block_android_auto"
    /** The [AndroidAutoBlock] that may be in place, which outlives the app. */
    private const val LEFT_BLOCKED = "android_auto_block"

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
            if (left != null && left != how && !unblock(context, left)) return
            // Someone else disabled it, so it isn't Slipstream's to enable again.
            if (how == AndroidAutoBlock.REFUSED || (left != how && !AndroidAuto.enabled(context))) return
            keepLeft(context, how)
            val blocked = Shell.blockAndroidAuto(how, holder)
            held = blocked == true
            if (blocked == false) keepLeft(context, null)
        }
    }

    private fun unblock(context: Context, left: AndroidAutoBlock): Boolean {
        if (!Shell.unblockAndroidAuto(left)) return false
        held = false
        keepLeft(context, null)
        return true
    }

    /** Written before blocking, in case the app dies meanwhile. */
    private fun keepLeft(context: Context, how: AndroidAutoBlock?) {
        Profiles.global(context).edit().putString(LEFT_BLOCKED, how?.name).commit()
    }
}
