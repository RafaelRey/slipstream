package io.github.cfraz89.slipstream.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/** Lays shortcuts out to suit their number and the space, paging once cells would get too small. */
object ShortcutGrid {
    /** Stored slots read back; more than any screen shows on a page. */
    const val MAX_SHORTCUTS = 48

    class Fit(val columns: Int, val rows: Int, val pages: Int) {
        val perPage get() = columns * rows
    }

    /** [count] cells over [width] by [height], none smaller than [minWidth] by [minHeight]. */
    fun fit(count: Int, width: Float, height: Float, minWidth: Float, minHeight: Float): Fit {
        if (count == 0) return Fit(1, 1, 1)
        val maxColumns = floor(width / minWidth).toInt().coerceAtLeast(1)
        val maxRows = if (height.isFinite()) floor(height / minHeight).toInt().coerceAtLeast(1) else count
        if (count > maxColumns * maxRows) {
            return Fit(maxColumns, maxRows, ceil(count / (maxColumns * maxRows).toFloat()).toInt())
        }
        var best = Fit(maxColumns, ceil(count / maxColumns.toFloat()).toInt(), 1)
        var bestCell = -1f
        var bestSpare = Int.MAX_VALUE
        for (columns in 1..min(maxColumns, count)) {
            val rows = ceil(count / columns.toFloat()).toInt()
            if (rows > maxRows) continue
            // The cell's smaller side, against the least it may be, bounds the icon.
            val cell = min(width / columns / minWidth, if (height.isFinite()) height / rows / minHeight else Float.MAX_VALUE)
            val spare = columns * rows - count
            if (cell > bestCell + 0.01f || (cell > bestCell - 0.01f && spare < bestSpare)) {
                best = Fit(columns, rows, 1)
                bestCell = cell
                bestSpare = spare
            }
        }
        return best
    }

    /** As few rows of [minHeight] as [count] needs at [minWidth] or wider, paging past [height]. */
    fun compact(count: Int, width: Float, height: Float, minWidth: Float, minHeight: Float): Fit {
        if (count == 0) return Fit(1, 1, 1)
        val maxColumns = floor(width / minWidth).toInt().coerceAtLeast(1)
        val maxRows = floor(height / minHeight).toInt().coerceAtLeast(1)
        val rows = ceil(count / maxColumns.toFloat()).toInt()
        if (rows > maxRows) return Fit(maxColumns, maxRows, ceil(count / (maxColumns * maxRows).toFloat()).toInt())
        return Fit(ceil(count / rows.toFloat()).toInt(), rows, 1)
    }

    /**
     * [items] in [fit]'s grid, row by row, a page at a time with dots under them when there are
     * more; [cell] draws one, or a gap when null.
     */
    @Composable
    fun <T> Pages(
        items: List<T>,
        fit: Fit,
        dot: Color,
        modifier: Modifier = Modifier,
        gap: Dp = 0.dp,
        cell: @Composable (T?, Modifier) -> Unit,
    ) {
        val pages = items.chunked(fit.perPage.coerceAtLeast(1)).ifEmpty { listOf(emptyList()) }
        val state = rememberPagerState { pages.size }
        Column(modifier) {
            HorizontalPager(state, Modifier.weight(1f).fillMaxWidth()) { page ->
                val shown = pages[page] + List(fit.perPage - pages[page].size) { null }
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    for (row in shown.chunked(fit.columns)) {
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            for (item in row) cell(item, Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
            }
            if (pages.size > 1) {
                Row(
                    Modifier.fillMaxWidth().height(DOTS).padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(pages.size) { i ->
                        Box(Modifier.size(8.dp).background(dot.copy(alpha = if (i == state.currentPage) 1f else 0.35f), CircleShape))
                    }
                }
            }
        }
    }

    /** Taken by [Pages]' dots when it pages. */
    val DOTS = 24.dp

    /**
     * [Pages] in the space it's given, fitting cells of at least [minWidth] by [minHeight]; [compact]
     * takes only the rows needed, each [minHeight] tall.
     */
    @Composable
    fun <T> Fitted(
        items: List<T>,
        minWidth: Dp,
        minHeight: Dp,
        dot: Color,
        modifier: Modifier = Modifier,
        gap: Dp = 0.dp,
        compact: Boolean = false,
        cell: @Composable (T?, Modifier) -> Unit,
    ) {
        BoxWithConstraints(modifier) {
            val fitting: (Dp) -> Fit = { height ->
                (if (compact) ::compact else ::fit)(items.size, maxWidth.value, height.value, (minWidth + gap).value, (minHeight + gap).value)
            }
            val bounded = constraints.hasBoundedHeight
            var fit = fitting(if (bounded) maxHeight + gap else Dp.Infinity)
            // Dots take from the height a page has.
            if (fit.pages > 1) fit = fitting(maxHeight + gap - DOTS)
            val size = if (bounded && !compact) {
                Modifier.fillMaxSize()
            } else {
                val dots = if (fit.pages > 1) DOTS else 0.dp
                Modifier.fillMaxWidth().height(minHeight * fit.rows + gap * (fit.rows - 1) + dots)
            }
            Pages(items, fit, dot, size, gap, cell)
        }
    }
}
