package io.github.cfraz89.slipstream.launcher

import android.graphics.Rect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt

/** Supplied by the app: bars home floats over its edges on one display; main thread. */
object HomeBars {
    /**
     * A bar in a window of its own over home and its apps, blurring what's under it; [rect] and
     * [corner] in px. While [flattened], it fills [flat] instead, square; [opaque] while that is.
     */
    class Panel(
        val rect: Rect,
        val corner: Float,
        val tint: Int,
        val flat: Rect? = null,
        val flattened: State<Boolean> = mutableStateOf(false),
        val opaque: State<Boolean> = flattened,
        val hidden: State<Boolean> = mutableStateOf(false),
        val content: @Composable () -> Unit,
    )

    /**
     * Dashboard side [index] in px, its panel or app below a [header] strip; [value] as [Prefs.side]
     * gives it. A [full] one is an app alone, shown as if fullscreen.
     */
    class Side(val index: Int, val rect: Rect, val header: Int, val value: String?, val full: Boolean = false) {
        val app get() = value?.takeUnless(Prefs::isPanel)
    }

    /**
     * In px: [insets] keep home's content clear of [panels]. [split] is empty without a dashboard.
     * Off the main thread: [openSplit], [fullscreen], [relayout].
     */
    class Bars(
        val displayId: Int,
        val insets: Rect,
        val panels: List<Panel>,
        val split: List<Side>,
        /** An app is over home. */
        val covered: State<Boolean>,
        /** Packages drawing their own caption bar, around its title. */
        val captioned: State<Set<String>>,
        /** Packages whose caption bar shows, a while after a touch on their tile. */
        val revealed: State<Set<String>>,
        val openSplit: () -> Unit,
        /** A side's app (a package) out of its tile, over home. */
        val fullscreen: (String) -> Unit,
        /** Applies changed sides. */
        val relayout: () -> Unit,
    )

    var current by mutableStateOf<Bars?>(null)

    /** Home's app drawer shows. */
    var drawerOpen by mutableStateOf(false)

    /** Set by home while it shows [current]: opens or closes its app drawer, from any thread. */
    @Volatile var toggleDrawer: (() -> Unit)? = null

    /** Of the area's short side. */
    private const val MARGIN = 0.025f

    /** An app's caption title, at the bar's start, in bar heights; apps drawing their own bar keep clear of it. */
    const val CAPTION_TITLE = 5

    /** [values] laid out as [layout] says; panels get a [header], apps a [caption] bar. */
    fun split(area: Rect, values: List<String?>, header: Int, layout: SplitLayout, caption: Int = header): List<Side> {
        val margin = (minOf(area.width(), area.height()) * MARGIN).roundToInt()
        val share = layout.share
        val inner = Rect(area).apply { inset(margin, margin) }
        fun side(index: Int, rect: Rect): Side {
            val value = values[index]
            return Side(index, rect, if (value != null && !Prefs.isPanel(value)) caption else header, value)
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
