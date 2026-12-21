package io.github.cfraz89.slipstream.launcher

import android.content.Context
import android.content.SharedPreferences

/** One of a widget's settings, edited from its edit button or the phone; stored per profile. */
sealed interface WidgetSetting {
    val title: String

    class Toggle(private val pref: String, override val title: String, private val default: Boolean = true) : WidgetSetting {
        fun on(context: Context) = Prefs.profile(context).getBoolean(pref, default)

        fun set(context: Context, on: Boolean) {
            Prefs.profile(context).edit().putBoolean(pref, on).apply()
        }
    }
}

/** The info widget's modules. */
enum class HomePart(val setting: WidgetSetting.Toggle) {
    CLOCK(WidgetSetting.Toggle("home_clock", "Clock")),
    WEATHER(WidgetSetting.Toggle("home_weather", "Weather")),
    MEDIA(WidgetSetting.Toggle("home_media", "Media"));

    fun shown(context: Context) = setting.on(context)
}

/**
 * How home's two sides share it: [stacked] one over the other, or with null across the long side;
 * the first taking [share], one of [SHARES]. At 0 or 1 only one side shows.
 */
data class SplitLayout(val stacked: Boolean?, val share: Float) {
    companion object {
        val SHARES = listOf(0f, 1 / 4f, 1 / 3f, 1 / 2f, 2 / 3f, 3 / 4f, 1f)
        val AUTO = SplitLayout(null, 0.5f)

        fun nearest(share: Float) = SHARES.minBy { kotlin.math.abs(it - share) }
    }
}

object Prefs {
    private const val FILE = "slipstream_launcher"
    private const val KEY_SIDE = "home_split_"
    private const val KEY_SPLIT_ORIENTATION = "home_split_orientation"
    private const val KEY_SPLIT_SHARE = "home_split_share"
    private const val AUTO = "auto"
    private const val VERTICAL = "vertical"
    private const val HORIZONTAL = "horizontal"

    /** Sides showing home's panels; no package can be named these. */
    const val SHORTCUTS = ":shortcuts"
    const val NOTIFICATIONS = ":notifications"
    const val OVERVIEW = ":overview"
    const val APPS = ":apps"
    const val SIDES = 2

    fun isPanel(side: String?) = side?.startsWith(":") == true

    /** A panel's [label] string and [icon] drawable. */
    class Panel(val value: String, val label: Int, val icon: Int, val settings: List<WidgetSetting> = emptyList())

    val PANELS = listOf(
        Panel(SHORTCUTS, R.string.shortcuts, io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_shortcuts),
        Panel(NOTIFICATIONS, R.string.notifications, io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_bell),
        Panel(OVERVIEW, R.string.overview, io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_clock, HomePart.entries.map { it.setting }),
        Panel(APPS, R.string.apps, io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_apps),
    )

    fun panel(side: String?) = PANELS.firstOrNull { it.value == side }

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

    fun splitLayout(context: Context): SplitLayout {
        val prefs = profile(context)
        val stacked = when (prefs.getString(KEY_SPLIT_ORIENTATION, null)) {
            VERTICAL -> true
            HORIZONTAL -> false
            else -> null
        }
        return SplitLayout(stacked, SplitLayout.nearest(prefs.getFloat(KEY_SPLIT_SHARE, 0.5f)))
    }

    fun setSplitLayout(context: Context, layout: SplitLayout) {
        val orientation = when (layout.stacked) {
            true -> VERTICAL
            false -> HORIZONTAL
            null -> AUTO
        }
        profile(context).edit().putString(KEY_SPLIT_ORIENTATION, orientation).putFloat(KEY_SPLIT_SHARE, layout.share).apply()
    }

    /** The sides and their split back to their defaults. */
    fun resetLayout(context: Context) {
        profile(context).edit().apply {
            repeat(SIDES) { remove(KEY_SIDE + it) }
            remove(KEY_SPLIT_ORIENTATION)
            remove(KEY_SPLIT_SHARE)
        }.apply()
    }

    fun string(context: Context, key: String, fallback: String): String =
        profile(context).getString(key, null) ?: get(context).getString(key, null) ?: fallback
}
