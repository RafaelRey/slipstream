package io.github.cfraz89.slipstream

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.HomeBars.Focus
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * The d-pad moves between home's panes and the navbar's buttons and entries as they're laid out;
 * over an app, [Action.NAVBAR] brings it to the navbar. Select, or a touch, enters a pane, giving it
 * the keys until home or, from a widget, back.
 */
object HomeFocus {
    /** Where the navbar's buttons and entries are, relative to home. */
    val navbar: MutableMap<Focus, Rect> = ConcurrentHashMap()

    /** The navbar lets go of the keys after this long without one. */
    private const val NAVBAR_IDLE_MS = 8_000L

    /** Ahead of [HomeBars.focus], which follows on the main thread. */
    private var current: Focus? = null
    /** What had focus before the navbar took it. */
    private var beforeNavbar: Focus? = null
    private val main = Handler(Looper.getMainLooper())
    private val idle = Runnable { synchronized(this) { if (onNavbar(current)) set(beforeNavbar) } }

    private class Target(val focus: Focus, val rect: Rect)

    fun onNavbar(focus: Focus?) = focus != null && focus !is Focus.Pane

    /** Whether home or the navbar took [action]. */
    @Synchronized
    fun claims(context: Context, action: Action, down: Boolean): Boolean {
        val panes = if (HomeBars.drawerOpen || Shell.coversHome()) emptyList() else panes(HomeBars.current)
        val onBar = onNavbar(current) && navbar.isNotEmpty() && !HomeBars.drawerOpen
        if (action != Action.NAVBAR && !onBar && panes.isEmpty()) return clear()
        val focused = current
        if (focused is Focus.Pane && focused.entered && action != Action.NAVBAR) {
            val widget = panes.firstOrNull { it.index == focused.index }?.app == null
            if (action != Action.HOME && !(widget && action == Action.BACK)) return false
            if (down) leave(focused)
            return true
        }
        val targets = panes.map { Target(Focus.Pane(it.index), it.rect) } +
            navbar.map { (focus, rect) -> Target(focus, Rect(rect)) }.sortedBy { it.rect.left + it.rect.top }
        if (targets.isEmpty()) return false
        when (action) {
            Action.NAVBAR -> if (down) toNavbar(targets)
            Action.NEXT -> if (down) step(targets, 1)
            Action.PREVIOUS -> if (down) step(targets, -1)
            Action.UP, Action.DOWN, Action.LEFT, Action.RIGHT -> if (down) move(targets, action)
            Action.SELECT -> if (down) select(context, panes, targets)
            Action.BACK -> {
                if (focused == null) return false
                if (down) set(if (onBar) beforeNavbar else null)
            }
            else -> return false
        }
        main.removeCallbacks(idle)
        if (onNavbar(current)) main.postDelayed(idle, NAVBAR_IDLE_MS)
        return true
    }

    /** A touch going down at [x], [y] on the display enters the pane under it. */
    @Synchronized
    fun touched(x: Float, y: Float) {
        val bars = HomeBars.current ?: return
        if (bars.covered.value || HomeBars.drawerOpen) return
        val at = panes(bars).firstOrNull { it.rect.contains((x - bars.view.left).toInt(), (y - bars.view.top).toInt()) }
        if (at != null && current != Focus.Pane(at.index, entered = true)) enter(at)
    }

    /** Sides with an app or a widget; an app alone fills the screen, as if no pane. */
    private fun panes(bars: HomeBars.Bars?) = bars?.split.orEmpty().filter { it.value != null && !it.full }

    /** Onto the navbar's home or apps button, or back from it. */
    private fun toNavbar(targets: List<Target>) {
        if (onNavbar(current)) return set(beforeNavbar)
        val bar = targets.filter { onNavbar(it.focus) }
        if (bar.isEmpty()) return
        beforeNavbar = current
        set(bar.firstOrNull { it.focus == Focus.Home || it.focus == Focus.Apps }?.focus ?: bar.first().focus)
    }

    private fun step(targets: List<Target>, by: Int) {
        val at = targets.indexOfFirst { it.focus == current }
        set(if (at < 0) targets.first().focus else targets[(at + by).mod(targets.size)].focus)
    }

    /** To the nearest target that way, preferring those in line; from a pane, the navbar is entered at its first entry. */
    private fun move(targets: List<Target>, way: Action) {
        val from = targets.firstOrNull { it.focus == current }?.rect ?: return set(targets.first().focus)
        val across = way == Action.LEFT || way == Action.RIGHT
        val best = targets.filter { it.focus != current && beyond(from, it.rect, way) }.minWithOrNull(
            compareBy<Target>({ !inLine(from, it.rect, across) }, { gap(from, it.rect, way) }, { offset(from, it.rect, across) }),
        ) ?: return
        val entering = current is Focus.Pane && best.focus !is Focus.Pane
        set(if (entering) (targets.firstOrNull { it.focus is Focus.Entry } ?: targets.firstOrNull { it.focus == Focus.Apps } ?: best).focus else best.focus)
    }

    private fun beyond(from: Rect, to: Rect, way: Action) = when (way) {
        Action.RIGHT -> to.left >= from.centerX() && to.centerX() > from.centerX()
        Action.LEFT -> to.right <= from.centerX() && to.centerX() < from.centerX()
        Action.DOWN -> to.top >= from.centerY() && to.centerY() > from.centerY()
        else -> to.bottom <= from.centerY() && to.centerY() < from.centerY()
    }

    private fun inLine(from: Rect, to: Rect, across: Boolean) =
        if (across) to.top < from.bottom && to.bottom > from.top else to.left < from.right && to.right > from.left

    private fun gap(from: Rect, to: Rect, way: Action) = maxOf(
        0,
        when (way) {
            Action.RIGHT -> to.left - from.right
            Action.LEFT -> from.left - to.right
            Action.DOWN -> to.top - from.bottom
            else -> from.top - to.bottom
        },
    )

    private fun offset(from: Rect, to: Rect, across: Boolean) =
        if (across) abs(to.centerY() - from.centerY()) else abs(to.centerX() - from.centerX())

    /** Enters a pane; a navbar button or entry acts, and hands back the keys. */
    private fun select(context: Context, panes: List<HomeBars.Side>, targets: List<Target>) {
        val focused = current ?: return step(targets, 1)
        if (focused is Focus.Pane) {
            panes.firstOrNull { it.index == focused.index }?.let(::enter)
            return
        }
        // Back leaves things as they were; the rest change what shows.
        set(beforeNavbar.takeIf { focused == Focus.Back })
        when (focused) {
            Focus.Back -> Variant.key(context, KeyEvent.KEYCODE_BACK)
            Focus.Home -> Variant.goHome(context)
            Focus.Apps -> Variant.allApps()
            is Focus.Entry -> Variant.switchTo(context, focused.entry)
            is Focus.Pane -> {}
        }
    }

    private fun enter(pane: HomeBars.Side) = set(Focus.Pane(pane.index, entered = true))

    private fun leave(pane: Focus.Pane) = set(pane.copy(entered = false))

    private fun clear(): Boolean {
        if (current != null) set(null)
        return false
    }

    /** Nothing focused, nor any pane holding the keys; for new bars, whose display may keep an old choice. */
    @Synchronized
    fun reset() {
        set(null)
        Shell.keysTo(null)
        keysTo = null
    }

    /** As the display was last told. */
    private var keysTo: String? = null

    /** The keys follow: an entered pane's app, or home for a widget's; the navbar takes them itself. */
    private fun set(focus: Focus?) {
        current = focus
        if (!onNavbar(focus)) beforeNavbar = null
        main.post { HomeBars.focus = focus }
        if (onNavbar(focus)) return
        val pane = (focus as? Focus.Pane)?.takeIf { it.entered }
        val keys = pane?.let { p -> panes(HomeBars.current).firstOrNull { it.index == p.index } }?.let { it.app ?: Variant.APP_ID }
        if (keys != keysTo) {
            keysTo = keys
            Shell.keysTo(keys)
        }
    }
}
