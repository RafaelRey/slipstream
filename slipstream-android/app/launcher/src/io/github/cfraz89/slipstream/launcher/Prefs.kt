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

/** How home's two sides share it: [stacked] one over the other, the first taking [share]. */
enum class SplitLayout(val title: String, val stacked: Boolean?, val share: Float) {
    /** Across the long side. */
    AUTO("Auto 50:50", null, 0.5f),
    AUTO_2_1("Auto 2:1", null, 2 / 3f),
    AUTO_1_2("Auto 1:2", null, 1 / 3f),
    VERTICAL_2_1("Vertical 2:1", true, 2 / 3f),
    VERTICAL_1_2("Vertical 1:2", true, 1 / 3f),
    VERTICAL_EVEN("Vertical 50:50", true, 0.5f),
    HORIZONTAL_2_1("Horizontal 2:1", false, 2 / 3f),
    HORIZONTAL_1_2("Horizontal 1:2", false, 1 / 3f),
    HORIZONTAL_EVEN("Horizontal 50:50", false, 0.5f),
    /** The first side alone. */
    SINGLE("Single", null, 1f),
    ;

    val pref get() = name.lowercase()
    val sides get() = if (this == SINGLE) 1 else 2
}

object Prefs {
    private const val FILE = "slipstream_launcher"
    private const val KEY_SIDE = "home_split_"
    private const val KEY_EXPANDED = "home_expanded"
    private const val KEY_SPLIT_LAYOUT = "home_split_layout"

    /** Sides showing home's panels; no package can be named these. */
    const val SHORTCUTS = ":shortcuts"
    const val NOTIFICATIONS = ":notifications"
    const val INFO_PANEL = ":info"
    const val APPS = ":apps"
    const val SIDES = 2
    const val NONE_EXPANDED = -1

    fun isPanel(side: String?) = side?.startsWith(":") == true

    fun get(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Supplied by the app. */
    @JvmStatic
    var profile: (Context) -> SharedPreferences = ::get

    /** Supplied by the app: false where its taskbar opens the drawer instead. */
    @JvmStatic
    var appsButton: (Context) -> Boolean = { true }

    /** The start (or top) side is 0. A package, a panel, or null for none yet. */
    fun side(context: Context, side: Int): String? {
        val prefs = profile(context)
        val key = KEY_SIDE + side
        if (prefs.contains(key)) return prefs.getString(key, null)?.ifEmpty { null }
        return if (side == 0) SHORTCUTS else NOTIFICATIONS
    }

    fun setSide(context: Context, side: Int, value: String?) {
        profile(context).edit().putString(KEY_SIDE + side, value.orEmpty()).apply()
    }

    /** The side filling home, or [NONE_EXPANDED] for the split. */
    fun expanded(context: Context): Int = profile(context).getInt(KEY_EXPANDED, NONE_EXPANDED)

    fun setExpanded(context: Context, side: Int) {
        profile(context).edit().putInt(KEY_EXPANDED, side).apply()
    }

    fun splitLayout(context: Context): SplitLayout {
        val pref = profile(context).getString(KEY_SPLIT_LAYOUT, null)
        return SplitLayout.entries.firstOrNull { it.pref == pref } ?: SplitLayout.AUTO
    }

    fun setSplitLayout(context: Context, layout: SplitLayout) {
        profile(context).edit().putString(KEY_SPLIT_LAYOUT, layout.pref).apply()
    }

    fun string(context: Context, key: String, fallback: String): String =
        profile(context).getString(key, null) ?: get(context).getString(key, null) ?: fallback
}
