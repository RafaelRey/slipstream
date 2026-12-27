package io.github.cfraz89.slipstream

import io.github.cfraz89.slipstream.launcher.HomeBars.Focus
import io.github.cfraz89.slipstream.launcher.HomeBars.FocusState
import kotlin.math.abs

/** In px. */
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
}

/** A side of home's split: its [app], or null for a widget. */
data class Pane(val index: Int, val app: String?, val bounds: Bounds)

data class Target(val focus: Focus, val bounds: Bounds)

/** What a key does besides moving the focus. */
sealed interface FocusEffect {
    data object Back : FocusEffect
    data object GoHome : FocusEffect
    data object OpenDrawer : FocusEffect
    data class Open(val entry: String) : FocusEffect
}

/** [claimed] keys go no further. */
data class FocusOutcome(val state: FocusState, val claimed: Boolean, val effect: FocusEffect? = null)

/** The d-pad on home, as a pure function of its state, home's panes and the navbar's targets. */
object HomeNavigation {
    fun onNavbar(focus: Focus?) = focus != null && focus !is Focus.Pane

    /** Home shows unless an app covers it ([covered]) or its drawer is open. */
    fun key(
        state: FocusState,
        action: Action,
        down: Boolean,
        panes: List<Pane>,
        navbar: List<Target>,
        covered: Boolean,
        drawerOpen: Boolean,
    ): FocusOutcome {
        // A release goes where its press went.
        if (!down) return FocusOutcome(state.copy(held = state.held - action), action in state.held)
        val out = press(state, action, panes, navbar, covered, drawerOpen)
        val held = if (out.claimed) state.held + action else state.held - action
        return out.copy(state = out.state.copy(held = held))
    }

    private fun press(
        state: FocusState,
        action: Action,
        panes: List<Pane>,
        navbar: List<Target>,
        covered: Boolean,
        drawerOpen: Boolean,
    ): FocusOutcome {
        val shown = if (covered || drawerOpen) emptyList() else panes
        val focus = state.focus
        // The navbar, taken by a long press, acts over the drawer too.
        val onBar = onNavbar(focus) && navbar.isNotEmpty()
        if (action != Action.NAVBAR && !onBar && shown.isEmpty()) return FocusOutcome(FocusState(), false)
        if (focus is Focus.Pane && focus.entered && action != Action.NAVBAR) {
            val widget = shown.firstOrNull { it.index == focus.index }?.app == null
            if (action != Action.HOME && !(widget && action == Action.BACK)) return FocusOutcome(state, false)
            return FocusOutcome(at(focus.copy(entered = false), state), true)
        }
        val targets = shown.map { Target(Focus.Pane(it.index), it.bounds) } + inBarOrder(navbar)
        if (targets.isEmpty()) return FocusOutcome(state, false)
        if (action == Action.BACK && focus == null) return FocusOutcome(state, false)
        if (action !in HANDLED) return FocusOutcome(state, false)
        return when (action) {
            Action.NAVBAR -> FocusOutcome(toNavbar(state, targets), true)
            Action.NEXT -> FocusOutcome(at(step(targets, focus, 1), state), true)
            Action.PREVIOUS -> FocusOutcome(at(step(targets, focus, -1), state), true)
            Action.UP, Action.DOWN, Action.LEFT, Action.RIGHT -> FocusOutcome(at(move(targets, focus, action), state), true)
            Action.SELECT -> select(state, shown, targets)
            else -> FocusOutcome(at(if (onBar) state.beforeNavbar else null, state), true)
        }
    }

    /** A touch on a pane enters it. */
    fun touched(state: FocusState, pane: Pane) = at(Focus.Pane(pane.index, entered = true), state)

    /** A while without a key on the navbar returns the focus. */
    fun idle(state: FocusState) = if (onNavbar(state.focus)) at(state.beforeNavbar, state) else state

    /** An entered pane's app takes the keys, or [home] for a widget's, also while the navbar has them; otherwise the top app does. */
    fun keysTo(state: FocusState, panes: List<Pane>, home: String): String? {
        val focus = (if (onNavbar(state.focus)) state.beforeNavbar else state.focus) as? Focus.Pane ?: return null
        if (!focus.entered) return null
        return panes.firstOrNull { it.index == focus.index }?.let { it.app ?: home }
    }

    private val HANDLED = setOf(
        Action.NAVBAR, Action.NEXT, Action.PREVIOUS, Action.UP, Action.DOWN, Action.LEFT, Action.RIGHT,
        Action.SELECT, Action.BACK,
    )

    /** Leaving the navbar forgets where it was taken from. */
    private fun at(focus: Focus?, state: FocusState) =
        state.copy(focus = focus, beforeNavbar = if (onNavbar(focus)) state.beforeNavbar else null)

    private fun inBarOrder(navbar: List<Target>) = navbar.sortedBy { it.bounds.left + it.bounds.top }

    /** Onto the navbar's home or apps button, or back from it. */
    private fun toNavbar(state: FocusState, targets: List<Target>): FocusState {
        if (onNavbar(state.focus)) return at(state.beforeNavbar, state)
        val bar = targets.filter { onNavbar(it.focus) }
        if (bar.isEmpty()) return state
        val to = bar.firstOrNull { it.focus == Focus.Home || it.focus == Focus.Apps } ?: bar.first()
        return state.copy(focus = to.focus, beforeNavbar = state.focus)
    }

    private fun step(targets: List<Target>, from: Focus?, by: Int): Focus {
        val at = targets.indexOfFirst { it.focus == from }
        return if (at < 0) targets.first().focus else targets[(at + by).mod(targets.size)].focus
    }

    /** To the nearest target that way, preferring those in line; from a pane, the navbar is entered at its first entry. */
    private fun move(targets: List<Target>, current: Focus?, way: Action): Focus? {
        val from = targets.firstOrNull { it.focus == current }?.bounds ?: return targets.first().focus
        val across = way == Action.LEFT || way == Action.RIGHT
        val best = targets.filter { it.focus != current && beyond(from, it.bounds, way) }.minWithOrNull(
            compareBy<Target>({ !inLine(from, it.bounds, across) }, { gap(from, it.bounds, way) }, { offset(from, it.bounds, across) }),
        ) ?: return current
        if (current !is Focus.Pane || best.focus is Focus.Pane) return best.focus
        return (targets.firstOrNull { it.focus is Focus.Entry } ?: targets.firstOrNull { it.focus == Focus.Apps } ?: best).focus
    }

    private fun beyond(from: Bounds, to: Bounds, way: Action) = when (way) {
        Action.RIGHT -> to.left >= from.centerX && to.centerX > from.centerX
        Action.LEFT -> to.right <= from.centerX && to.centerX < from.centerX
        Action.DOWN -> to.top >= from.centerY && to.centerY > from.centerY
        else -> to.bottom <= from.centerY && to.centerY < from.centerY
    }

    private fun inLine(from: Bounds, to: Bounds, across: Boolean) =
        if (across) to.top < from.bottom && to.bottom > from.top else to.left < from.right && to.right > from.left

    private fun gap(from: Bounds, to: Bounds, way: Action) = maxOf(
        0,
        when (way) {
            Action.RIGHT -> to.left - from.right
            Action.LEFT -> from.left - to.right
            Action.DOWN -> to.top - from.bottom
            else -> from.top - to.bottom
        },
    )

    private fun offset(from: Bounds, to: Bounds, across: Boolean) =
        if (across) abs(to.centerY - from.centerY) else abs(to.centerX - from.centerX)

    /** Enters a pane; a navbar button or entry acts, Back returning the focus, the rest clearing it. */
    private fun select(state: FocusState, panes: List<Pane>, targets: List<Target>): FocusOutcome {
        val focus = state.focus ?: return FocusOutcome(at(step(targets, null, 1), state), true)
        if (focus is Focus.Pane) {
            val pane = panes.firstOrNull { it.index == focus.index } ?: return FocusOutcome(state, true)
            return FocusOutcome(touched(state, pane), true)
        }
        val effect = when (focus) {
            Focus.Back -> FocusEffect.Back
            Focus.Home -> FocusEffect.GoHome
            Focus.Apps -> FocusEffect.OpenDrawer
            is Focus.Entry -> FocusEffect.Open(focus.entry)
            is Focus.Pane -> null
        }
        return FocusOutcome(at(state.beforeNavbar.takeIf { focus == Focus.Back }, state), true, effect)
    }
}
