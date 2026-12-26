package io.github.cfraz89.slipstream

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.floor
import kotlin.math.roundToInt
import io.github.cfraz89.slipstream.ui.R as UiR

/** Where a dragged tile lands, in the rows without it. */
private sealed interface Drop {
    data class Join(val row: Int, val at: Int) : Drop
    data class NewRow(val at: Int) : Drop
    data object Hide : Drop
}

/**
 * The phone remote's rows as tiles, like Quick Settings' editor: long-press a tile and drag it into a row
 * to share its width, between rows for one of its own, or down to the tray to hide it. Tiles and rows
 * make room where it would land as it's dragged.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteEditor(preview: (List<List<RemoteControl>>?) -> Unit, onChanged: () -> Unit) {
    val context = LocalContext.current
    val apps = SlipstreamMode.isOn(context)
    var rows by remember { mutableStateOf(RemoteControl.rows(context)) }
    var dragging by remember { mutableStateOf<RemoteControl?>(null) }
    var layoutOpen by remember { mutableStateOf(false) }
    // Functions of state, as the drag handlers outlive the composition they were made in.
    // Without Slipstream mode, Apps stays where it is but out of sight.
    fun visible() = rows.map { row -> row.filter { apps || it != RemoteControl.APPS } }.filter { it.isNotEmpty() }
    fun base() = dragging.let { d -> visible().map { row -> row.filter { it != d } }.filter { it.isNotEmpty() } }
    val visible = visible()
    val hidden = RemoteControl.entries.filter { c -> (apps || c != RemoteControl.APPS) && visible.none { c in it } }

    var pointer by remember { mutableStateOf(Offset.Zero) }
    var grab by remember { mutableStateOf(Offset.Zero) }
    var drop by remember { mutableStateOf<Drop?>(null) }
    // Picking up and dropping swap a tile for its space in place, so nothing moves then.
    var snapping by remember { mutableStateOf(false) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var canvas by remember { mutableStateOf(Rect.Zero) }
    var tray by remember { mutableStateOf(Rect.Zero) }
    val tileBounds = remember { mutableStateMapOf<RemoteControl, Rect>() }
    val density = LocalDensity.current
    val pitch = with(density) { (TILE_HEIGHT + ROW_GAP).toPx() }
    val tileHeight = with(density) { TILE_HEIGHT.toPx() }
    val padTop = with(density) { CANVAS_PAD_TOP.toPx() }
    val padSide = with(density) { CANVAS_PAD_SIDE.toPx() }
    val slack = with(density) { 48.dp.toPx() }

    val base = base()

    // From the rows' resting places, which the space opening up doesn't move.
    fun target(at: Offset, dragged: RemoteControl): Drop? {
        val base = base()
        if (tray.contains(at)) return Drop.Hide
        if (at.x < canvas.left || at.x > canvas.right || at.y < canvas.top - slack || at.y > canvas.bottom + slack) return null
        val local = at.y - canvas.top - padTop
        if (local < 0 || base.isEmpty()) return Drop.NewRow(0)
        val row = floor(local / pitch).toInt()
        if (row >= base.size) return Drop.NewRow(base.size)
        val within = local - row * pitch
        val edge = tileHeight / 4
        val joinable = dragged.canJoin(base[row])
        return when {
            within > tileHeight -> Drop.NewRow(row + 1)
            !joinable -> Drop.NewRow(if (within < tileHeight / 2) row else row + 1)
            within < edge -> Drop.NewRow(row)
            within > tileHeight - edge -> Drop.NewRow(row + 1)
            else -> {
                val width = (canvas.width - padSide * 2) / base[row].size
                Drop.Join(row, base[row].indices.count { canvas.left + padSide + (it + 0.5f) * width < at.x })
            }
        }
    }

    fun save(next: List<List<RemoteControl>>) {
        var saved = next
        if (!apps) rows.indexOfFirst { RemoteControl.APPS in it }.takeIf { it >= 0 }?.let { i ->
            saved = saved.toMutableList().apply { add(minOf(i, size), listOf(RemoteControl.APPS)) }
        }
        rows = saved
        RemoteControl.setRows(context, saved)
        onChanged()
    }

    fun proposed(at: Drop, dragged: RemoteControl): List<List<RemoteControl>> {
        val next = base().map { it.toMutableList() }.toMutableList()
        when (at) {
            is Drop.Join -> next[at.row].add(at.at.coerceAtMost(next[at.row].size), dragged)
            is Drop.NewRow -> next.add(at.at.coerceAtMost(next.size), mutableListOf(dragged))
            Drop.Hide -> {}
        }
        return next
    }

    androidx.compose.runtime.SideEffect {
        preview(dragging?.let { control -> drop?.let { proposed(it, control) } })
    }

    LaunchedEffect(snapping, dragging) {
        if (snapping && dragging == null) {
            withFrameNanos {}
            snapping = false
        }
    }

    // On the whole editor, as a lifted tile leaves the canvas and would take its gesture with it.
    val drag = Modifier.pointerInput(apps) {
        detectDragGesturesAfterLongPress(
            onDragStart = { start ->
                val at = origin + start
                val control = RemoteControl.entries.firstOrNull { c ->
                    (apps || c != RemoteControl.APPS) && tileBounds[c]?.contains(at) == true
                } ?: return@detectDragGesturesAfterLongPress
                val tile = tileBounds.getValue(control)
                // Its space opens where it was, which the rows without it can't place.
                val shown = visible()
                val row = shown.indexOfFirst { control in it }
                snapping = true
                dragging = control
                grab = at - tile.topLeft
                pointer = at
                drop = when {
                    row < 0 -> target(pointer, control)
                    shown[row].size > 1 -> Drop.Join(row, shown[row].indexOf(control))
                    else -> Drop.NewRow(row)
                }
            },
            onDragEnd = {
                val control = dragging
                val at = drop
                snapping = true
                if (control != null && at != null) save(proposed(at, control))
                dragging = null
                drop = null
            },
            onDragCancel = {
                dragging = null
                drop = null
            },
        ) { change, amount ->
            val control = dragging ?: return@detectDragGesturesAfterLongPress
            change.consume()
            snapping = false
            pointer += amount
            drop = target(pointer, control)
        }
    }

    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().onGloballyPositioned { origin = it.boundsInRoot().topLeft }.then(drag)) {
        Column {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(colors.surfaceContainerHigh)
                    .border(2.dp, colors.primary, RoundedCornerShape(24.dp))
                    .onGloballyPositioned { canvas = it.boundsInRoot() }
                    .padding(start = CANVAS_PAD_SIDE, end = CANVAS_PAD_SIDE, top = CANVAS_PAD_TOP, bottom = CANVAS_PAD_TOP - ROW_GAP),
            ) {
                if (base.isEmpty() && dragging == null) {
                    Text(
                        "Drag tiles here",
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 36.dp),
                    )
                }
                for (gap in 0..base.size) {
                    GapSlot(drop == Drop.NewRow(gap), snapping)
                    if (gap < base.size) {
                        val row = base[gap]
                        Row(Modifier.fillMaxWidth().height(TILE_HEIGHT)) {
                            for (slot in 0..row.size) {
                                TileSlot(drop == Drop.Join(gap, slot), snapping)
                                if (slot < row.size) {
                                    val control = row[slot]
                                    key(control) {
                                        Tile(
                                            control,
                                            Modifier
                                                .weight(1f)
                                                .padding(horizontal = TILE_GAP / 2)
                                                .onGloballyPositioned { tileBounds[control] = it.boundsInRoot() },
                                            onSettings = if (control == RemoteControl.REMOTE) {
                                                { layoutOpen = true }
                                            } else {
                                                null
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(ROW_GAP))
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "Unused",
                color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(24.dp))
                    .background(if (drop == Drop.Hide) colors.surfaceContainerHighest else colors.surfaceContainer)
                    .onGloballyPositioned { tray = it.boundsInRoot() }
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (control in hidden) {
                    key(control) {
                        Tile(
                            control,
                            Modifier
                                .width(TRAY_TILE)
                                .onGloballyPositioned { tileBounds[control] = it.boundsInRoot() }
                                .alpha(if (dragging == control) 0.3f else 1f),
                        )
                    }
                }
            }
        }

        dragging?.let { control ->
            val width = with(density) { (tileBounds[control]?.width ?: 0f).toDp() }
            Tile(
                control,
                Modifier
                    .zIndex(1f)
                    .offset { (pointer - grab - origin).round() }
                    .width(width),
                lifted = true,
            )
        }
    }
    if (layoutOpen) {
        RemoteLayoutScreen(context) {
            layoutOpen = false
            onChanged()
        }
    }
}

/** A row's worth of space between rows, open where the tile would land. */
@Composable
private fun GapSlot(open: Boolean, snapping: Boolean) {
    val shown by animateFloatAsState(if (open) 1f else 0f, if (snapping) snap() else MaterialTheme.motionScheme.fastSpatialSpec(), label = "gap")
    if (shown <= 0f) return
    Box(Modifier.fillMaxWidth().height((TILE_HEIGHT + ROW_GAP) * shown).clipToBounds()) {
        Space(Modifier.fillMaxWidth().height(TILE_HEIGHT).padding(horizontal = TILE_GAP / 2))
    }
}

/** A tile's share of a row, open where the tile would land. */
@Composable
private fun RowScope.TileSlot(open: Boolean, snapping: Boolean) {
    val shown by animateFloatAsState(if (open) 1f else 0f, if (snapping) snap() else MaterialTheme.motionScheme.fastSpatialSpec(), label = "slot")
    if (shown <= 0f) return
    Box(Modifier.weight(shown).padding(horizontal = TILE_GAP / 2 * shown).clipToBounds()) {
        Space(Modifier.fillMaxSize())
    }
}

@Composable
private fun Space(modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(16.dp)).border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(16.dp)))
}

/** [onSettings] adds a settings button at the end. */
@Composable
private fun Tile(control: RemoteControl, modifier: Modifier, lifted: Boolean = false, onSettings: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val tint = if (lifted) colors.onPrimaryContainer else colors.onSecondaryContainer
    Row(
        modifier
            .height(TILE_HEIGHT)
            .clip(RoundedCornerShape(16.dp))
            .background(if (lifted) colors.primaryContainer else colors.secondaryContainer)
            .padding(start = 12.dp, end = if (onSettings != null) 0.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(control.icon), null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            control.title,
            Modifier.weight(1f),
            color = tint,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (onSettings != null) {
            IconButton(onClick = onSettings) {
                Icon(painterResource(UiR.drawable.ic_sl_settings), "${control.title} settings", tint = tint, modifier = Modifier.size(20.dp))
            }
        }
    }
}

private fun Offset.round() = IntOffset(x.roundToInt(), y.roundToInt())

private val ROW_GAP = 8.dp
private val TILE_GAP = 8.dp
private val TILE_HEIGHT = 56.dp
private val TRAY_TILE = 156.dp
private val CANVAS_PAD_TOP = 12.dp
/** With the tiles' own half gaps, 12 dp to the edge. */
private val CANVAS_PAD_SIDE = 8.dp
