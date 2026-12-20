package io.github.cfraz89.slipstream

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable

/** The launcher's shortcuts, then the display's other open apps. */
object Taskbar {
    /** Of the navbar's contents. */
    const val ICON = 0.85f
    /** Along the bar per app, of the navbar's thickness. */
    const val PITCH = 1.2f
    val PILL = Color.rgb(0x26, 0x2a, 0x31)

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
