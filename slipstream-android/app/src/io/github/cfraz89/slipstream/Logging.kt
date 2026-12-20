package io.github.cfraz89.slipstream

import android.content.Context

/** Whether the app keeps logs and stream samples, and how much space they may take. */
object Logging {
    private const val PREF_ON = "logging"
    private const val PREF_MAX_MB = "log_max_mb"
    val SIZES_MB = listOf(10, 25, 50, 100)
    private const val DEFAULT_MB = 50
    /** The app log's files; the system log has four. */
    const val APP_FILES = 10
    const val SYSTEM_FILES = 4

    fun on(context: Context) = Profiles.global(context).getBoolean(PREF_ON, true)

    fun maxMb(context: Context) = Profiles.global(context).getInt(PREF_MAX_MB, DEFAULT_MB)

    fun setOn(context: Context, on: Boolean) = Profiles.global(context).edit().putBoolean(PREF_ON, on).apply()

    fun setMaxMb(context: Context, mb: Int) = Profiles.global(context).edit().putInt(PREF_MAX_MB, mb).apply()

    /** Half the allowance each for the app and system logs. */
    fun appFileKb(context: Context) = maxMb(context) * 1024 / 2 / APP_FILES

    fun systemFileKb(context: Context) = maxMb(context) * 1024 / 2 / SYSTEM_FILES
}
