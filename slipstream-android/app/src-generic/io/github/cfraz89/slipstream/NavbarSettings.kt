package io.github.cfraz89.slipstream

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.ui.R
import kotlin.math.abs
import kotlin.math.roundToInt

/** The connected or last connected head unit's screen, in panel pixels; else a common one. */
private fun screenOf(context: Context): Pair<Int, Int> =
    headUnitScreen(context, Profiles.currentId(context)) ?: (1080 to 600)

private val RULE = 36.dp
private val RULE_GAP = 6.dp
private val FRAME_MAX_HEIGHT = 280.dp
private val HANDLE_TOUCH = 32.dp

/**
 * The navbar on a sketch of the head unit's screen: a rule along each edge places it there, or the
 * corner's [Navbar.Edge.AUTO]; so does a tap near an edge. Its handle drags its size in steps.
 */
@Composable
fun NavbarFrame(onChange: () -> Unit) {
    val context = LocalContext.current
    val (w, h) = remember { screenOf(context) }
    var edge by remember { mutableStateOf(Navbar.edge(context)) }
    var size by remember { mutableIntStateOf(Navbar.size(context)) }
    fun changed() {
        Session.current?.navbarChanged()
        onChange()
    }
    fun choose(chosen: Navbar.Edge) {
        if (chosen == edge) return
        edge = chosen
        Navbar.setEdge(context, chosen)
        changed()
    }
    val placed = Navbar.placed(edge, w, h)
    val auto = edge == Navbar.Edge.AUTO
    Heading("Placement") {
        ResetButton {
            edge = Navbar.Edge.BOTTOM
            size = 100
            Navbar.setEdge(context, edge)
            Navbar.setSize(context, size)
            changed()
        }
    }
    HeadingNote("Tap an edge to move the navbar there, drag its handle to resize")
    SectionCard(MaterialTheme.colorScheme.surfaceContainer, padding = PaddingValues(16.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val aspect = w / h.toFloat()
            val frameHeight = ((maxWidth - (RULE + RULE_GAP) * 2) / aspect).coerceAtMost(FRAME_MAX_HEIGHT)
            val frameWidth = frameHeight * aspect
            @Composable
            fun rule(side: Navbar.Edge, modifier: Modifier) =
                EdgeRule(side.title, edge == side, auto && placed == side, modifier) { choose(side) }
            Column(verticalArrangement = Arrangement.spacedBy(RULE_GAP)) {
                Row(horizontalArrangement = Arrangement.spacedBy(RULE_GAP)) {
                    EdgeRule("Auto", auto, false, Modifier.size(RULE), R.drawable.ic_sl_rotate) { choose(Navbar.Edge.AUTO) }
                    rule(Navbar.Edge.TOP, Modifier.width(frameWidth).height(RULE))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(RULE_GAP)) {
                    rule(Navbar.Edge.LEFT, Modifier.width(RULE).height(frameHeight))
                    Frame(w, h, placed, size, Modifier.size(frameWidth, frameHeight), ::choose, { size = it }) {
                        Navbar.setSize(context, size)
                        changed()
                    }
                    rule(Navbar.Edge.RIGHT, Modifier.width(RULE).height(frameHeight))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(RULE_GAP)) {
                    Spacer(Modifier.width(RULE))
                    rule(Navbar.Edge.BOTTOM, Modifier.width(frameWidth).height(RULE))
                }
            }
        }
    }
}

/** Filled when [chosen]; tinted when Auto [previews] it. */
@Composable
private fun EdgeRule(label: String, chosen: Boolean, previews: Boolean, modifier: Modifier, icon: Int? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        when {
            chosen -> colors.primary
            previews -> colors.secondaryContainer
            else -> colors.surfaceContainerHighest
        },
        label = "rule",
    )
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(background)
            .selectable(chosen, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Icon(painterResource(icon), label, Modifier.size(20.dp), tint = if (chosen) colors.onPrimary else colors.onSurfaceVariant)
    }
}

/** A [w] by [h] screen with the bar on [edge] at [percent]; [onSize] while dragged, [onSized] after. */
@Composable
private fun Frame(
    w: Int,
    h: Int,
    edge: Navbar.Edge,
    percent: Int,
    modifier: Modifier,
    onEdge: (Navbar.Edge) -> Unit,
    onSize: (Int) -> Unit,
    onSized: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val margin = remember { Navbar.dockMargin(context) }
    val steps = remember { (Navbar.SIZES step Navbar.SIZE_STEP).associateWith { Navbar.thicknessAt(context, it) } }
    BoxWithConstraints(
        modifier.clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainerHighest)
            .pointerInput(w, h) {
                detectTapGestures { at ->
                    val x = at.x / size.width
                    val y = at.y / size.height
                    val nearest = listOf(
                        Navbar.Edge.LEFT to x, Navbar.Edge.RIGHT to 1 - x, Navbar.Edge.TOP to y, Navbar.Edge.BOTTOM to 1 - y,
                    ).minBy { it.second }.first
                    onEdge(nearest)
                }
            },
    ) {
        val density = LocalDensity.current
        val scale = constraints.maxWidth / w.toFloat()
        val thickness = steps[percent] ?: Navbar.thicknessAt(context, percent)
        val vertical = edge == Navbar.Edge.LEFT || edge == Navbar.Edge.RIGHT
        val bar = Rect(0, 0, w, h).apply {
            when (edge) {
                Navbar.Edge.TOP -> bottom = top + thickness + 2 * margin
                Navbar.Edge.LEFT -> right = left + thickness + 2 * margin
                Navbar.Edge.RIGHT -> left = right - thickness - 2 * margin
                else -> top = bottom - thickness - 2 * margin
            }
            inset(margin, margin)
        }
        with(density) {
            Box(
                Modifier.offset((bar.left * scale).toDp(), (bar.top * scale).toDp())
                    .size((bar.width() * scale).toDp(), (bar.height() * scale).toDp())
                    .clip(RoundedCornerShape((Navbar.corner(thickness) * scale).toDp()))
                    .background(colors.primary),
                contentAlignment = Alignment.Center,
            ) {
                Text("${percent / 100f}×", style = MaterialTheme.typography.labelSmall, color = colors.onPrimary, maxLines = 1)
            }
            // On the bar's inner edge.
            val touch = HANDLE_TOUCH.toPx()
            val handle = when (edge) {
                Navbar.Edge.TOP -> Offset(bar.centerX() * scale - touch / 2, bar.bottom * scale - touch / 2)
                Navbar.Edge.LEFT -> Offset(bar.right * scale - touch / 2, bar.centerY() * scale - touch / 2)
                Navbar.Edge.RIGHT -> Offset(bar.left * scale - touch / 2, bar.centerY() * scale - touch / 2)
                else -> Offset(bar.centerX() * scale - touch / 2, bar.top * scale - touch / 2)
            }
            var dragged by remember { mutableStateOf<Float?>(null) }
            val held = dragged != null
            val grip by animateColorAsState(if (held) colors.primary else colors.onSurfaceVariant, label = "grip")
            Box(
                Modifier.offset { IntOffset(handle.x.roundToInt(), handle.y.roundToInt()) }.size(HANDLE_TOUCH)
                    .pointerInput(edge) {
                        detectDragGestures(
                            onDragStart = { dragged = thickness.toFloat() },
                            onDragEnd = { dragged = null; onSized() },
                            onDragCancel = { dragged = null; onSized() },
                        ) { change, amount ->
                            change.consume()
                            val inward = when (edge) {
                                Navbar.Edge.TOP -> amount.y
                                Navbar.Edge.LEFT -> amount.x
                                Navbar.Edge.RIGHT -> -amount.x
                                else -> -amount.y
                            }
                            val target = (dragged ?: return@detectDragGestures) + inward / scale
                            dragged = target
                            val nearest = steps.minBy { abs(it.value - target) }.key
                            if (nearest != percent) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSize(nearest)
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(if (vertical) 6.dp else 40.dp, if (vertical) 40.dp else 6.dp)
                        .background(grip, CircleShape),
                )
            }
        }
    }
}

/** The bar at [size] percent for [context]'s profile, laid along its edge, [length] long. */
private fun barFor(context: Context, length: Int, vertical: Boolean, size: Int = Navbar.size(context)): Navbar.Bar {
    val thickness = Navbar.thicknessAt(context, size)
    return Navbar.Bar(if (vertical) Rect(0, 0, thickness, length) else Rect(0, 0, length, thickness), vertical, Navbar.padding(context))
}

/** Of the head unit's screen, the bar's length where it's placed. */
private fun barLength(context: Context): Pair<Int, Boolean> {
    val (w, h) = screenOf(context)
    val vertical = Navbar.placed(Navbar.edge(context), w, h).let { it == Navbar.Edge.LEFT || it == Navbar.Edge.RIGHT }
    return (if (vertical) h else w) - 2 * Navbar.dockMargin(context) to vertical
}

private val PREVIEW_MAX_HEIGHT = 320.dp

/** The navbar as the head unit shows it, scaled to fit; tapped to edit its modules. */
@Composable
fun NavbarPreview(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val (w, h) = remember { screenOf(context) }
    val (length, vertical) = barLength(context)
    val bar = barFor(context, length, vertical)
    val shown = remember(bar) {
        BarWindow.Shown(context, Rect(0, 0, w, h), bar, Variant.barsInDisplay(context), tint = 1f, preview = true)
    }
    DisposableEffect(shown) { onDispose { shown.close() } }
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val scale = minOf(
            constraints.maxWidth / bar.rect.width().toFloat(),
            with(density) { PREVIEW_MAX_HEIGHT.toPx() } / bar.rect.height(),
        )
        with(density) {
            Box(
                Modifier.size((bar.rect.width() * scale).toDp(), (bar.rect.height() * scale).toDp())
                    .clip(RoundedCornerShape((Navbar.corner(bar.thickness) * scale).toDp()))
                    .background(Color(Navbar.BACKGROUND))
                    .clickable { context.startActivity(Profiles.editing(context, Intent(context, NavbarModulesActivity::class.java))) },
            ) {
                CompositionLocalProvider(LocalBarScale provides scale) { shown.NavbarPanel() }
            }
        }
    }
}

/** Modules dragged onto the bar, along it and off it; laid out as the bar does. */
class NavbarModulesActivity : ComponentActivity(), ProfileEditor {
    override val editingProfile: String? get() = intent.getStringExtra(Profiles.EXTRA_PROFILE)

    /** A module on the bar; spacers repeat, so each has its own [id]. */
    private class Slot(val id: Long, val part: Navbar.Part)

    private var nextId = 0L
    private val slots = mutableStateListOf<Slot>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        load(Navbar.modules(this))
        setContent {
            SlipstreamTheme {
                Page({
                    TopBar("Navbar modules", onBack = { finish() }) {
                        ResetButton {
                            load(Navbar.DEFAULT_MODULES)
                            save()
                        }
                    }
                }) {
                    HeadingNote("Drag modules onto the bar, along it to reorder, off it to remove")
                    Editor()
                }
            }
        }
    }

    private fun load(modules: List<Navbar.Part>) {
        slots.clear()
        slots += modules.map { Slot(nextId++, it) }
    }

    private fun save() {
        Navbar.setModules(this, slots.map { it.part })
        Session.current?.navbarChanged()
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Editor() {
        val context = this
        val (w, h) = remember { screenOf(context) }
        val bar = remember { barFor(context, barLength(context).first, false) }
        val shown = remember { BarWindow.Shown(context, Rect(0, 0, w, h), bar, Variant.barsInDisplay(context), tint = 1f, preview = true) }
        DisposableEffect(shown) { onDispose { shown.close() } }
        val haptics = LocalHapticFeedback.current
        var root by remember { mutableStateOf<LayoutCoordinates?>(null) }
        // Each slot's and palette module's bounds in the editor, for picking up and placing.
        val slotBounds = remember { HashMap<Long, androidx.compose.ui.geometry.Rect>() }
        val paletteBounds = remember { HashMap<Navbar.Part, androidx.compose.ui.geometry.Rect>() }
        var barBounds by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
        var held by remember { mutableStateOf<Slot?>(null) }
        var heldSize by remember { mutableStateOf(IntSize.Zero) }
        var grab by remember { mutableStateOf(Offset.Zero) }
        var pointer by remember { mutableStateOf(Offset.Zero) }
        val holding = held
        val reach = barBounds.height
        val over = holding != null && pointer.y in (barBounds.top - reach)..(barBounds.bottom + reach)
        val rest = slots.filter { it.id != holding?.id }
        val at = if (over) rest.count { (slotBounds[it.id]?.center?.x ?: 0f) < pointer.x } else null
        val onBar = slots.map { it.part }.toSet()
        val palette = Navbar.Part.entries.filter { it.offered(context) && (it == Navbar.Part.SPACER || it !in onBar) }
        fun placed(coords: LayoutCoordinates) = root?.localBoundingBoxOf(coords) ?: androidx.compose.ui.geometry.Rect.Zero
        BoxWithConstraints(
            Modifier.fillMaxWidth()
                .onGloballyPositioned { root = it }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { start ->
                            val slot = slots.firstOrNull { slotBounds[it.id]?.contains(start) == true }
                            val part = slot?.part ?: paletteBounds.entries.firstOrNull { it.value.contains(start) }?.key
                                ?: return@detectDragGestures
                            val from = slot?.let { slotBounds[it.id] } ?: paletteBounds.getValue(part)
                            held = slot ?: Slot(nextId++, part)
                            heldSize = IntSize(from.width.roundToInt(), from.height.roundToInt())
                            grab = start - from.topLeft
                            pointer = start
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        onDragEnd = {
                            val slot = held ?: return@detectDragGestures
                            val index = at
                            slots.removeAll { it.id == slot.id }
                            if (index != null) slots.add(index.coerceAtMost(slots.size), slot)
                            held = null
                            save()
                        },
                        onDragCancel = { held = null },
                    ) { change, amount ->
                        if (held == null) return@detectDragGestures
                        change.consume()
                        pointer += amount
                    }
                },
        ) {
            val density = LocalDensity.current
            val scale = constraints.maxWidth / bar.rect.width().toFloat()
            val barHeight = with(density) { (bar.thickness * scale).toDp() }
            CompositionLocalProvider(LocalBarScale provides scale) {
                Column {
                    Row(
                        Modifier.fillMaxWidth().height(barHeight)
                            .clip(RoundedCornerShape(with(density) { (Navbar.corner(bar.thickness) * scale).toDp() }))
                            .background(Color(Navbar.BACKGROUND))
                            .onGloballyPositioned { barBounds = placed(it) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val shownSlots: List<Slot?> = if (at == null) rest else rest.toMutableList<Slot?>().apply { add(at, null) }
                        val first = shownSlots.firstOrNull()?.part ?: holding?.part
                        if (first?.status == true) Spacer(Modifier.width(shown.endInset(bar)))
                        shownSlots.forEachIndexed { i, slot ->
                            val part = slot?.part ?: holding!!.part
                            shown.Gap(bar, shownSlots.getOrNull(i - 1)?.part ?: (if (i > 0) holding?.part else null), part)
                            val flex = if (part.flexible) Modifier.weight(1f).fillMaxHeight() else Modifier
                            if (slot == null) {
                                // Where the held module would go.
                                Box(
                                    (if (part.flexible) flex else with(density) { Modifier.size(heldSize.width.toDp(), barHeight) })
                                        .padding(2.dp).dashed(MaterialTheme.colorScheme.primary),
                                )
                            } else {
                                Box(
                                    flex.onGloballyPositioned { slotBounds[slot.id] = placed(it) }
                                        .then(if (part == Navbar.Part.SPACER) Modifier.padding(2.dp).dashed(Color(Navbar.FOREGROUND).copy(alpha = 0.4f)) else Modifier),
                                    contentAlignment = Alignment.Center,
                                ) { shown.Module(bar, part, if (part.flexible) Modifier.fillMaxSize() else Modifier) }
                            }
                        }
                        val last = shownSlots.lastOrNull()?.part ?: holding?.part
                        if (last?.status == true) Spacer(Modifier.width(shown.endInset(bar)))
                    }
                    Heading("Modules")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (part in palette) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    Modifier.height(barHeight)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(Navbar.BACKGROUND))
                                        .onGloballyPositioned { paletteBounds[part] = placed(it) }
                                        .then(if (part.flexible) Modifier.width(barHeight * 2.5f) else Modifier.padding(horizontal = 8.dp))
                                        .alpha(if (holding?.part == part && part != Navbar.Part.SPACER) 0.4f else 1f),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (part == Navbar.Part.SPACER) {
                                        Box(Modifier.fillMaxSize().padding(4.dp).dashed(Color(Navbar.FOREGROUND).copy(alpha = 0.4f)))
                                    } else {
                                        shown.Module(bar, part, if (part.flexible) Modifier.fillMaxSize() else Modifier)
                                    }
                                }
                                Text(part.title, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
                if (holding != null) {
                    with(density) {
                        Box(
                            Modifier.offset { (pointer - grab).let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } }
                                .size(heldSize.width.toDp(), heldSize.height.toDp())
                                .shadow(8.dp, RoundedCornerShape(12.dp))
                                .background(Color(Navbar.BACKGROUND), RoundedCornerShape(12.dp))
                                .alpha(if (over) 1f else 0.6f),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (holding.part == Navbar.Part.SPACER) {
                                Box(Modifier.fillMaxSize().padding(4.dp).dashed(Color(Navbar.FOREGROUND).copy(alpha = 0.4f)))
                            } else {
                                shown.Module(bar, holding.part, if (holding.part.flexible) Modifier.fillMaxSize() else Modifier)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A dashed rounded border inside the bounds. */
private fun Modifier.dashed(color: Color) = drawBehind {
    val stroke = 1.5.dp.toPx()
    val dash = 5.dp.toPx()
    drawRoundRect(
        color,
        topLeft = Offset(stroke / 2, stroke / 2),
        size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius(8.dp.toPx()),
        style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))),
    )
}
