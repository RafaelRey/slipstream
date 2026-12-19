package io.github.cfraz89.slipstream.launcher

import android.content.Context
import android.content.SharedPreferences

enum class HomePart(private val pref: String, val title: String) {
    CLOCK("home_clock", "Clock"),
    WEATHER("home_weather", "Weather"),
    MEDIA("home_media", "Media");

    fun shown(context: Context) = Prefs.profile(context).getBoolean(pref, true)

    fun setShown(context: Context, on: Boolean) {
        Prefs.profile(context).edit().putBoolean(pref, on).apply()
    }
}

object Prefs {
    private const val FILE = "slipstream_launcher"

    private const val KEY_COLUMNS = "grid_columns"
    private const val KEY_ROWS = "grid_rows"

    const val DEFAULT_COLUMNS = 3
    const val DEFAULT_ROWS = 2

    const val MIN_COLUMNS = 1
    const val MAX_COLUMNS = 8
    const val MIN_ROWS = 1
    const val MAX_ROWS = 6

    fun get(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Supplied by the app. */
    @JvmStatic
    var profile: (Context) -> SharedPreferences = ::get

    /** Supplied by the app: false where its taskbar opens the drawer instead. */
    @JvmStatic
    var appsButton: (Context) -> Boolean = { true }

    fun columns(context: Context): Int = int(context, KEY_COLUMNS, DEFAULT_COLUMNS)

    fun rows(context: Context): Int = int(context, KEY_ROWS, DEFAULT_ROWS)

    /** Falls back to the launcher's own legacy value. */
    private fun int(context: Context, key: String, fallback: Int) =
        profile(context).getInt(key, get(context).getInt(key, fallback))

    fun string(context: Context, key: String, fallback: String): String =
        profile(context).getString(key, null) ?: get(context).getString(key, null) ?: fallback

    fun slotCount(context: Context): Int = columns(context) * rows(context)

    fun setColumns(context: Context, value: Int) =
        put(context, KEY_COLUMNS, value.coerceIn(MIN_COLUMNS, MAX_COLUMNS))

    fun setRows(context: Context, value: Int) =
        put(context, KEY_ROWS, value.coerceIn(MIN_ROWS, MAX_ROWS))

    /** The grid changes shape, so the launchers showing it refresh. */
    private fun put(context: Context, key: String, value: Int) {
        profile(context).edit().putInt(key, value).apply()
        ShortcutStore.listeners.forEach { it() }
    }
}
