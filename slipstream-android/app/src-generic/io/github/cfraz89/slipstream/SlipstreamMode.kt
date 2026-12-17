package io.github.cfraz89.slipstream

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log

/** Slipstream mode or Android Auto, per profile and switchable mid-session; plus the listening switch. */
object SlipstreamMode {
    private const val PREF = "mode"
    /** Stored value. */
    private const val SLIPSTREAM = "unlimited"
    private const val ANDROID_AUTO = "android_auto"

    /** Unset or unknown values mean Slipstream mode. */
    fun isOn(context: Context) = Variant.prefs(context).getString(PREF, SLIPSTREAM) != ANDROID_AUTO

    fun setOn(context: Context, on: Boolean, from: String) {
        Log.i("slipstream", "Mode: ${if (on) "Slipstream" else "Android Auto"}, from $from")
        Variant.prefs(context).edit().putString(PREF, if (on) SLIPSTREAM else ANDROID_AUTO).commit()
        AndroidAutoSwitch.refresh(context)
        Session.current?.layoutChanged()
    }

    fun name(context: Context) = if (isOn(context)) "Slipstream mode" else "Android Auto"

    /** What a connected-device foreground service needs to start. */
    fun ready(context: Context) =
        SettingsActivity.PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Disconnect turns it off. */
    fun isListening(context: Context) = Profiles.global(context).getBoolean("listening", true)

    fun setListening(context: Context, on: Boolean) {
        Profiles.global(context).edit().putBoolean("listening", on).apply()
    }

    fun listen(context: Context) {
        if (!ready(context) || !isListening(context)) return
        context.startForegroundService(Intent(context, SlipstreamService::class.java))
    }
}
