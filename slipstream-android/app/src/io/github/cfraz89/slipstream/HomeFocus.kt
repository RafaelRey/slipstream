package io.github.cfraz89.slipstream

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.HomeBars.Focus
import io.github.cfraz89.slipstream.launcher.HomeBars.FocusState
import java.util.concurrent.ConcurrentHashMap

/** Runs [HomeNavigation] on [HomeBars.focusState], acting on its effects and routing the keys it derives. */
object HomeFocus {
    /** Where the navbar's buttons and entries are, relative to home. */
    val navbar: MutableMap<Focus, Rect> = ConcurrentHashMap()

    /** The navbar lets go of the keys after this long without one. */
    private const val NAVBAR_IDLE_MS = 8_000L

    private val main = Handler(Looper.getMainLooper())
    private val idle = Runnable { synchronized(this) { set(HomeNavigation.idle(HomeBars.focusState)) } }

    fun onNavbar(focus: Focus?) = HomeNavigation.onNavbar(focus)

    /** Whether home or the navbar took [action]. */
    @Synchronized
    fun claims(context: Context, action: Action, down: Boolean): Boolean {
        val navbar = navbar.map { (focus, rect) -> Target(focus, rect.bounds()) }
        val drawer = HomeBars.drawerOpen
        val out = HomeNavigation.key(HomeBars.focusState, action, down, panes(), navbar, !drawer && Shell.coversHome(), drawer)
        set(out.state)
        when (val effect = out.effect) {
            FocusEffect.Back -> DeviceDisplay.key(context, KeyEvent.KEYCODE_BACK)
            FocusEffect.GoHome -> DeviceDisplay.goHome(context)
            FocusEffect.OpenDrawer -> DeviceDisplay.allApps()
            is FocusEffect.Open -> DeviceDisplay.switchTo(context, effect.entry)
            null -> {}
        }
        if (out.claimed && down) {
            main.removeCallbacks(idle)
            if (onNavbar(out.state.focus)) main.postDelayed(idle, NAVBAR_IDLE_MS)
        }
        return out.claimed
    }

    /** A touch going down at [x], [y] on the display enters the pane under it. */
    @Synchronized
    fun touched(x: Float, y: Float) {
        val bars = HomeBars.current ?: return
        if (bars.covered.value || HomeBars.drawerOpen) return
        val at = panes().firstOrNull { it.bounds.contains((x - bars.view.left).toInt(), (y - bars.view.top).toInt()) }
        if (at != null) set(HomeNavigation.touched(HomeBars.focusState, at))
    }

    /** For new bars, whose display may keep an old choice of keys. */
    @Synchronized
    fun reset() {
        keysTo = null
        Shell.keysTo(null)
        set(FocusState())
    }

    /** Sides with an app or a widget; an app alone fills the screen, as if no pane. */
    private fun panes() = HomeBars.current?.split.orEmpty().filter { it.value != null && !it.full }
        .map { Pane(it.index, it.app, it.rect.bounds()) }

    private fun Rect.bounds() = Bounds(left, top, right, bottom)

    /** As the display was last told. */
    private var keysTo: String? = null

    private fun set(state: FocusState) {
        HomeBars.focusState = state
        val keys = HomeNavigation.keysTo(state, panes(), APP_ID)
        if (keys != keysTo) {
            keysTo = keys
            Shell.keysTo(keys)
        }
    }
}
