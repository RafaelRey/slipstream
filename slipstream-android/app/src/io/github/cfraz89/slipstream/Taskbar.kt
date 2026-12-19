package io.github.cfraz89.slipstream

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable

/** The launcher's shortcuts, then the display's other open apps. Cells are numbered from the bar's start. */
object Taskbar {
    /** Of the navbar's contents. */
    const val ICON = 0.85f
    /** Of the navbar's thickness: clear of the home button, and per cell. */
    private const val START = 0.15f
    private const val PITCH = 1.3f
    val PILL = Color.rgb(0x26, 0x2a, 0x31)

    /** Before the first cell, along the bar. */
    fun inset(bar: Navbar.Bar) = bar.thickness * START

    /** Along the bar, per cell. */
    fun pitch(bar: Navbar.Bar) = bar.thickness * PITCH

    /** Of [cell]'s start, from the bar's start. */
    fun start(bar: Navbar.Bar, cell: Int): Float = inset(bar) + pitch(bar) * cell

    /** Apps that fit. */
    fun capacity(bar: Navbar.Bar): Int {
        val length = bar.length - 2 * inset(bar)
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
