package io.github.cfraz89.slipstream.launcher

import android.graphics.Rect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.cfraz89.slipstream.shared
import kotlin.math.roundToInt

/** Supplied by the app: bars home floats over its edges on one display; main thread. */
object HomeBars {
    /**
     * A bar in a window of its own over home and its apps, blurring what's under it; [rect] and
     * [corner] in px. While [flattened], it fills [flat] instead, square and opaque. While
     * [collapsed], it shrinks to [grip], opaque. Touches pass through one not [touchable].
     */
    class Panel(
        val rect: Rect,
        val corner: Float,
        val tint: Int,
        val flat: Rect? = null,
        val flattened: State<Boolean> = mutableStateOf(false),
        val hidden: State<Boolean> = mutableStateOf(false),
        val grip: Rect? = null,
        val collapsed: State<Boolean> = mutableStateOf(false),
        val touchable: Boolean = true,
        val content: @Composable (showGrip: Boolean) -> Unit,
    )

    /** What the d-pad has on home. */
    sealed interface Focus {
        /** Side [index]; its app takes the keys once [entered]. */
        data class Pane(val index: Int, val entered: Boolean = false) : Focus

        /** A taskbar entry, as [Taskbar] names it. */
        data class Entry(val entry: String) : Focus

        /** The navbar's back button. */
        data object Back : Focus

        /** The navbar's app drawer button, on home. */
        data object Apps : Focus

        /** The navbar's home button, over an app. */
        data object Home : Focus
    }

    /** What the d-pad has, and what it had before the navbar took it. */
    /** [held]: keys whose press home took, so their releases are home's too. */
    data class FocusState(val focus: Focus? = null, val beforeNavbar: Focus? = null, val held: Set<Enum<*>> = emptySet())

    enum class PaneLook { NONE, HIGHLIGHTED, ENTERED, DIMMED }

    fun paneLook(focus: Focus?, index: Int, covered: Boolean) = when {
        covered || focus !is Focus.Pane -> PaneLook.NONE
        focus.index == index -> if (focus.entered) PaneLook.ENTERED else PaneLook.HIGHLIGHTED
        focus.entered -> PaneLook.DIMMED
        else -> PaneLook.NONE
    }

    /** Written by the d-pad's thread. */
    var focusState by shared { mutableStateOf(FocusState()) }

    val focus get() = focusState.focus

    /**
     * Dashboard side [index] in px, its panel or app below a [header] strip; [value] as [Prefs.side]
     * gives it. A [full] one is an app alone, shown as if fullscreen.
     */
    class Side(val index: Int, val rect: Rect, val header: Int, val value: String?, val full: Boolean = false) {
        val app get() = value?.takeUnless(Prefs::isPanel)
    }

    /**
     * In px: [insets] keep home's content clear of [panels]. [split] is empty without a dashboard.
     * Off the main thread: [openSplit], [relayout].
     */
    class Bars(
        val displayId: Int,
        val insets: Rect,
        val panels: List<Panel>,
        val split: List<Side>,
        /** An app is over home. */
        val covered: State<Boolean>,
        val openSplit: () -> Unit,
        /** Applies changed sides. */
        val relayout: () -> Unit,
        /** Home's place on the display, which the rects are relative to. */
        val view: Rect = Rect(),
    )

    var current by shared { mutableStateOf<Bars?>(null) }

    /** Home's app drawer shows. */
    var drawerOpen by shared { mutableStateOf(false) }

    /** Set by home while it shows [current]: opens or closes its app drawer, from any thread. */
    @Volatile var toggleDrawer: (() -> Unit)? = null

    /** Of the area's short side. */
    private const val MARGIN = 0.025f

    /** [values] laid out as [layout] says; each side below a [header]. */
    fun split(area: Rect, values: List<String?>, header: Int, layout: SplitLayout): List<Side> {
        val margin = (minOf(area.width(), area.height()) * MARGIN).roundToInt()
        val share = layout.share
        val inner = Rect(area).apply { inset(margin, margin) }
        fun side(index: Int, rect: Rect): Side {
            return Side(index, rect, header, values[index])
        }
        // The other side's app isn't laid out, so it's never docked.
        val alone = when {
            share >= 1f -> 0
            share <= 0f -> 1
            else -> null
        }
        if (alone != null) {
            val value = values[alone]
            return if (value != null && !Prefs.isPanel(value)) listOf(Side(alone, Rect(area), 0, value, full = true)) else listOf(side(alone, inner))
        }
        val wide = layout.stacked?.not() ?: (area.width() >= area.height())
        val cut = if (wide) area.left + (area.width() * share).roundToInt() else area.top + (area.height() * share).roundToInt()
        val half = margin / 2
        val first = Rect(inner).apply { if (wide) right = cut - half else bottom = cut - half }
        val second = Rect(inner).apply { if (wide) left = cut + half else top = cut + half }
        return listOf(side(0, first), side(1, second))
    }
}
