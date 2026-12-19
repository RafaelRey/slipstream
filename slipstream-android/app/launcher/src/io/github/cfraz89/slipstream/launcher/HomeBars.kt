package io.github.cfraz89.slipstream.launcher

import android.graphics.Rect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/** Supplied by the app: bars home floats over its edges on one display; main thread. */
object HomeBars {
    /** A bar in a window of its own over home, blurring what's under it; [rect] and [corner] in px. */
    class Panel(val rect: Rect, val corner: Float, val tint: Int, val content: @Composable () -> Unit)

    /** Dashboard side [index] in px, its app below a [header] strip; [value] as [Prefs.side] gives it. */
    class Side(val index: Int, val rect: Rect, val header: Int, val value: String?, val expanded: Boolean)

    /**
     * In px: [insets] keep home's content clear of [panels]. [split] is empty without a dashboard.
     * Off the main thread: [openSplit], [picking], [relayout].
     */
    class Bars(
        val displayId: Int,
        val insets: Rect,
        val panels: List<Panel>,
        val split: List<Side>,
        val openSplit: () -> Unit,
        /** Clears the side being picked for of its app; null docks them all. */
        val picking: (Int?) -> Unit,
        /** Applies changed sides or expansion. */
        val relayout: () -> Unit,
    )

    var current by mutableStateOf<Bars?>(null)

    /** Set by home while it shows [current]: opens or closes its app drawer, from any thread. */
    @Volatile var toggleDrawer: (() -> Unit)? = null

    /** Of the area's short side. */
    private const val MARGIN = 0.025f

    /** [values] laid out as [layout] says, or [expanded] alone. */
    fun split(
        area: Rect,
        values: List<String?>,
        header: Int,
        layout: SplitLayout,
        expanded: Int = Prefs.NONE_EXPANDED,
    ): List<Side> {
        val margin = (minOf(area.width(), area.height()) * MARGIN).roundToInt()
        if (layout == SplitLayout.SINGLE) {
            return listOf(Side(0, Rect(area).apply { inset(margin, margin) }, header, values[0], false))
        }
        if (expanded in values.indices) {
            return listOf(Side(expanded, Rect(area).apply { inset(margin, margin) }, header, values[expanded], true))
        }
        val share = layout.share
        val inner = Rect(area).apply { inset(margin, margin) }
        val wide = layout.stacked?.not() ?: (area.width() >= area.height())
        val cut = if (wide) area.left + (area.width() * share).roundToInt() else area.top + (area.height() * share).roundToInt()
        val half = margin / 2
        val first = Rect(inner).apply { if (wide) right = cut - half else bottom = cut - half }
        val second = Rect(inner).apply { if (wide) left = cut + half else top = cut + half }
        return listOf(Side(0, first, header, values[0], false), Side(1, second, header, values[1], false))
    }
}
