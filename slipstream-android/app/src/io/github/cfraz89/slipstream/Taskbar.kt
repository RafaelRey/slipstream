package io.github.cfraz89.slipstream

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import kotlin.math.roundToInt

/**
 * All apps, the launcher's shortcuts, then the display's other open apps, drawn into the stream
 * beside the display like the [SystemBar]. Cells are square, numbered from the bar's start:
 * [ALL_APPS], then the apps.
 */
object Taskbar {
    private const val PREF = "taskbar"
    private const val KEY_EDGE = "taskbar_edge"
    /** Glove sized. */
    private const val THICKNESS_DP = 64
    /** Of the bar's thickness: an icon, and the space before the first cell and after the last. */
    private const val ICON = 0.6f
    private const val END = 0.2f
    /** Between all apps and the apps. */
    private const val SPLIT = 0.3f
    /** Of an embedded bar's contents. */
    private const val EMBEDDED_ICON = 0.85f
    /** Of an embedded bar's thickness: clear of the home button, and per cell. */
    private const val EMBEDDED_START = 0.6f
    private const val EMBEDDED_PITCH = 1.4f
    private val BACKGROUND = Color.rgb(0x1a, 0x1d, 0x22)
    private val PILL = Color.rgb(0x26, 0x2a, 0x31)
    private val FOREGROUND = Color.rgb(0xe2, 0xe2, 0xe9)

    const val NONE = -1
    const val ALL_APPS = 0

    enum class Edge(val title: String) {
        /** Between the system bar's buttons and status; [AUTO] without the system bar. */
        SYSTEM_BAR("In system bar"),
        /** Bottom of a portrait display, left of a landscape one. */
        AUTO("Auto"),
        BOTTOM("Bottom"),
        TOP("Top"),
        LEFT("Left"),
        RIGHT("Right"),
        ;

        val pref get() = name.lowercase()
    }

    fun isOn(context: Context) = Variant.TASKBAR && Variant.setting(context, PREF, "true").toBoolean()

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

    /** Takes the taskbar off an edge of [display], or puts it in [systemBar]; null when hidden. */
    fun place(context: Context, display: Rect, systemBar: SystemBar.Bar?, address: String?, scale: Int?): SystemBar.Bar? {
        if (!isOn(context) || !Variant.showsAndroid(context)) return null
        val chosen = edge(context)
        if (chosen == Edge.SYSTEM_BAR && systemBar != null) {
            return SystemBar.Bar(SystemBar.middle(context, systemBar), false, systemBar.padding, embedded = true)
        }
        val thickness = (THICKNESS_DP * ScreenStream.density(context, address, scale) / 160f).roundToInt()
        val edge = chosen.takeIf { it != Edge.AUTO && it != Edge.SYSTEM_BAR }
            ?: if (display.height() > display.width()) Edge.BOTTOM else Edge.LEFT
        val bar = Rect(display)
        when (edge) {
            Edge.TOP -> { display.top += thickness; bar.bottom = display.top }
            Edge.LEFT -> { display.left += thickness; bar.right = display.left }
            Edge.RIGHT -> { display.right -= thickness; bar.left = display.right }
            else -> { display.bottom -= thickness; bar.top = display.bottom }
        }
        return SystemBar.Bar(bar, edge == Edge.LEFT || edge == Edge.RIGHT, 0)
    }

    /** Before the first cell, along the bar. */
    private fun inset(bar: SystemBar.Bar) = bar.thickness * if (bar.embedded) EMBEDDED_START else END

    /** Along the bar, per cell. */
    private fun pitch(bar: SystemBar.Bar) = bar.thickness * if (bar.embedded) EMBEDDED_PITCH else 1f

    /** Between [ALL_APPS] and the apps. */
    private fun split(bar: SystemBar.Bar) = if (bar.embedded) 0f else bar.thickness * SPLIT

    /** Of [cell]'s centre, from the bar's start. */
    private fun centre(bar: SystemBar.Bar, cell: Int): Float =
        inset(bar) + pitch(bar) * (cell + 0.5f) + if (cell > ALL_APPS) split(bar) else 0f

    /** The cell nearest [along], from the bar's start. */
    private fun cellAt(bar: SystemBar.Bar, along: Float): Int {
        val apps = along - inset(bar) - pitch(bar) - split(bar)
        val cell = if (apps < -split(bar) / 2) ALL_APPS else 1 + maxOf(0f, apps / pitch(bar)).toInt()
        return cell.coerceIn(ALL_APPS, capacity(bar))
    }

    /** Apps that fit after [ALL_APPS]. */
    fun capacity(bar: SystemBar.Bar): Int {
        val length = (if (bar.vertical) bar.rect.height() else bar.rect.width()) - 2 * inset(bar) - split(bar)
        return maxOf(0, (length / pitch(bar)).toInt() - 1)
    }

    /** On the home screen, where it's drawn over the blurred wallpaper. */
    fun seeThrough(bar: SystemBar.Bar, active: String?, home: String) = !bar.embedded && active == home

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

    private fun appOf(entry: String) = entry.substringBefore('/')

    private val icons = HashMap<String, Drawable?>()

    @Synchronized
    private fun icon(context: Context, entry: String): Drawable? = icons.getOrPut(entry) {
        try {
            ComponentName.unflattenFromString(entry)?.let { context.packageManager.getActivityIcon(it) }
                ?: context.packageManager.getApplicationIcon(entry)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }

    /**
     * [apps] as [arrange] gives them; [active] is the package on top, marked. [seeThrough] leaves
     * the background clear, for the relay to fill.
     */
    @Synchronized
    fun render(
        context: Context, bar: SystemBar.Bar, apps: List<String>, active: String?, pressed: Int = NONE, seeThrough: Boolean = false,
    ): Bitmap {
        val image = Bitmap.createBitmap(bar.rect.width(), bar.rect.height(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        if (!seeThrough) canvas.drawColor(if (bar.embedded) SystemBar.BACKGROUND else BACKGROUND)
        val t = bar.thickness.toFloat()
        if (bar.embedded) {
            // A pill around its cells sets it apart from the system bar.
            val half = pitch(bar) * 0.45f
            val edge = bar.padding.toFloat()
            canvas.drawRoundRect(
                centre(bar, ALL_APPS) - half, edge, centre(bar, apps.size) + half, t - edge,
                t / 2, t / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PILL },
            )
        }
        fun at(cell: Int, draw: (Float, Float) -> Unit) {
            val along = centre(bar, cell)
            if (bar.vertical) draw(t / 2, along) else draw(along, t / 2)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = FOREGROUND }
        val size = if (bar.embedded) (t - 2 * bar.padding) * EMBEDDED_ICON else t * ICON

        if (pressed != NONE) {
            val half = minOf(t * 0.45f, size * 0.5f + t * 0.12f)
            val lit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0xc0, 0x3a, 0x3f, 0x4a) }
            at(pressed) { x, y -> canvas.drawRoundRect(x - half, y - half, x + half, y + half, half * 0.45f, half * 0.45f, lit) }
        }

        at(ALL_APPS) { x, y ->
            val step = size * 0.25f
            for (row in -1..1) for (column in -1..1) {
                canvas.drawCircle(x + column * step, y + row * step, size * 0.075f, paint)
            }
        }

        apps.forEachIndexed { i, app ->
            at(i + 1) { x, y ->
                icon(context, app)?.let {
                    it.setBounds((x - size / 2).roundToInt(), (y - size / 2).roundToInt(), (x + size / 2).roundToInt(), (y + size / 2).roundToInt())
                    it.draw(canvas)
                }
                if (appOf(app) == active) {
                    // Towards the display on a side bar, under the icon otherwise.
                    val gap = size / 2 + (t - size) / 4
                    val dot = size * 0.06f
                    if (bar.vertical) canvas.drawCircle(x + gap, y, dot, paint) else canvas.drawCircle(x, y + gap, dot, paint)
                }
            }
        }
        return image
    }

    /**
     * Routes touches on the bar to its cells, which fire on release over the same cell, and the
     * rest to [inner]. A pointer stays with whichever it went down on.
     */
    fun touch(inner: Touch, bar: SystemBar.Bar, tap: (Int) -> Unit, shown: (Int) -> Unit = {}): Touch = object : Touch {
        private val pressed = IntArray(16) { NONE }
        private val onBar = BooleanArray(16)
        private val r = bar.rect

        override fun touch(action: Int, pointer: Int, panelX: Float, panelY: Float) {
            val slot = Math.floorMod(pointer, pressed.size)
            val inside = panelY >= r.top && panelY < r.bottom && panelX >= r.left && panelX < r.right
            val along = if (bar.vertical) panelY - r.top else panelX - r.left
            // Padding and gaps belong to the nearest cell.
            val cell = if (inside) cellAt(bar, along) else NONE
            if (action == Touch.DOWN) {
                onBar[slot] = inside
                pressed[slot] = cell
                if (inside) shown(cell)
            }
            if (!onBar[slot]) {
                inner.touch(action, pointer, panelX, panelY)
                return
            }
            if (action == Touch.UP) {
                if (cell != NONE && cell == pressed[slot]) tap(cell)
                shown(NONE)
                pressed[slot] = NONE
            }
        }
    }
}
