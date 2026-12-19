package io.github.cfraz89.slipstream

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Drawable
import kotlin.math.roundToInt

/** The launcher's shortcuts, then the display's other open apps. Cells are numbered from the bar's start. */
object Taskbar {
    private const val PREF = "taskbar"
    private const val KEY_EDGE = "taskbar_edge"
    /** Glove sized. */
    private const val THICKNESS_DP = 64
    /** Of the bar's thickness: an icon, and the space before the first cell and after the last. */
    const val ICON = 0.6f
    private const val END = 0.2f
    /** Of an embedded bar's contents. */
    const val EMBEDDED_ICON = 0.85f
    /** Of an embedded bar's thickness: clear of the home button, and per cell. */
    private const val EMBEDDED_START = 0.6f
    private const val EMBEDDED_PITCH = 1.4f
    val BACKGROUND = Color.rgb(0x1a, 0x1d, 0x22)
    val PILL = Color.rgb(0x26, 0x2a, 0x31)

    enum class Edge(val title: String) {
        /** Between the system bar's buttons and status; hidden without the system bar. */
        SYSTEM_BAR("System bar"),
        /** [SYSTEM_BAR] on a portrait display, left of a landscape one. */
        AUTO("Auto"),
        TOP("Top"),
        LEFT("Left"),
        RIGHT("Right"),
        ;

        val pref get() = name.lowercase()
    }

    /** Drawn by the launcher, so only with the bars in the display. */
    fun isOn(context: Context) = Variant.barsInDisplay(context) && Variant.setting(context, PREF, "true").toBoolean()

    fun setOn(context: Context, on: Boolean) {
        Variant.prefs(context).edit().putString(PREF, on.toString()).commit()
    }

    fun edge(context: Context): Edge {
        val pref = Variant.setting(context, KEY_EDGE, "")
        return Edge.entries.firstOrNull { it.pref == pref } ?: Edge.SYSTEM_BAR
    }

    fun setEdge(context: Context, edge: Edge) {
        Variant.prefs(context).edit().putString(KEY_EDGE, edge.pref).commit()
    }

    /** Takes the taskbar off an edge of [apps], or puts it in [systemBar]; null when hidden. */
    fun place(context: Context, apps: Rect, systemBar: SystemBar.Bar?, address: String?, scale: Int?): SystemBar.Bar? {
        if (!isOn(context) || !Variant.showsAndroid(context)) return null
        val portrait = apps.height() > apps.width()
        val chosen = edge(context).let { if (it == Edge.AUTO) (if (portrait) Edge.SYSTEM_BAR else Edge.LEFT) else it }
        if (chosen == Edge.SYSTEM_BAR) {
            systemBar ?: return null
            return SystemBar.Bar(SystemBar.middle(context, systemBar), false, systemBar.padding, embedded = true)
        }
        val margin = SystemBar.dockMargin(context, address, scale)
        val strip = (THICKNESS_DP * ScreenStream.density(context, address, scale) / 160f).roundToInt() + 2 * margin
        val bar = Rect(apps)
        when (chosen) {
            Edge.TOP -> { apps.top += strip; bar.bottom = apps.top }
            Edge.RIGHT -> { apps.right -= strip; bar.left = apps.right }
            else -> { apps.left += strip; bar.right = apps.left }
        }
        bar.inset(margin, margin)
        return SystemBar.Bar(bar, chosen != Edge.TOP, 0)
    }

    /** Before the first cell, along the bar. */
    fun inset(bar: SystemBar.Bar) = bar.thickness * if (bar.embedded) EMBEDDED_START else END

    /** Along the bar, per cell. */
    fun pitch(bar: SystemBar.Bar) = bar.thickness * if (bar.embedded) EMBEDDED_PITCH else 1f

    /** Of [cell]'s start, from the bar's start. */
    fun start(bar: SystemBar.Bar, cell: Int): Float = inset(bar) + pitch(bar) * cell

    /** Apps that fit. */
    fun capacity(bar: SystemBar.Bar): Int {
        val length = (if (bar.vertical) bar.rect.height() else bar.rect.width()) - 2 * inset(bar)
        return maxOf(0, (length / pitch(bar)).toInt())
    }

    /**
     * The launcher's shortcuts as components, then the open apps of [recent] (top first) not among
     * them as packages. Open apps keep their places in [shown], newly opened ones join the end, and
     * the least recent go when there's no room.
     */
    fun arrange(shown: List<String>, pinned: List<ComponentName>, recent: List<String>, capacity: Int): List<String> {
        val shortcuts = pinned.take(capacity).map { it.flattenToString() }
        val pinnedApps = pinned.map { it.packageName }.toSet()
        val kept = recent.filter { it !in pinnedApps }.take(capacity - shortcuts.size).toSet()
        val open = shown.filter { it in kept } + recent.reversed().filter { it in kept && it !in shown }
        return shortcuts + open
    }

    fun appOf(entry: String) = entry.substringBefore('/')

    private val icons = HashMap<String, Drawable?>()

    @Synchronized
    fun icon(context: Context, entry: String): Drawable? = icons.getOrPut(entry) {
        try {
            ComponentName.unflattenFromString(entry)?.let { context.packageManager.getActivityIcon(it) }
                ?: context.packageManager.getApplicationIcon(entry)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }
}
