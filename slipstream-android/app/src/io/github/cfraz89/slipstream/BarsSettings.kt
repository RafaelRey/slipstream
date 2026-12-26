package io.github.cfraz89.slipstream

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as Bounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.graphics.drawable.toBitmap
import io.github.cfraz89.slipstream.Navbar.Kind
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.Prefs
import io.github.cfraz89.slipstream.launcher.ShortcutStore
import io.github.cfraz89.slipstream.launcher.Wallpapers
import io.github.cfraz89.slipstream.ui.R
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/** Relative to the editor centre, with each edge one unit away. */
private fun nearestEdge(point: Offset): Navbar.Edge = when {
    abs(point.x) > abs(point.y) -> if (point.x > 0) Navbar.Edge.RIGHT else Navbar.Edge.LEFT
    point.y > 0 -> Navbar.Edge.BOTTOM
    else -> Navbar.Edge.TOP
}

private val Navbar.Edge.vertical get() = this == Navbar.Edge.LEFT || this == Navbar.Edge.RIGHT

private val Navbar.Edge.normal: Offset
    get() = when (this) {
        Navbar.Edge.LEFT -> Offset(-1f, 0f)
        Navbar.Edge.RIGHT -> Offset(1f, 0f)
        Navbar.Edge.TOP -> Offset(0f, -1f)
        else -> Offset(0f, 1f)
    }

/** Between the centres of a bar's pills. */
private val PILL_PITCH = 72.dp

private val MODULE_FRAME = Color.White.copy(alpha = 0.16f)

/** The navbar's and status bar's modules, sizes and visibility, and the navbar's position. */
class BarsSettings(private val context: Context) {
    /** The [nth] [part] on [kind], or one in the tray. */
    private data class Slot(val part: Navbar.Part, val kind: Kind? = null, val nth: Int = 0)
    private class Drag(val slot: Slot, val pointer: Offset)
    private class Target(val kind: Kind, val index: Int)

    private var modules by mutableStateOf(Navbar.modules(context))
    private var edge by mutableStateOf(Navbar.edge(context))
    private val percents = mutableStateMapOf<Kind, Int>().apply { Kind.entries.forEach { put(it, Navbar.size(context, it)) } }

    private fun percent(kind: Kind) = percents.getValue(kind)

    // Keep the smallest modules touchable while the screen preview shows the exact scale.
    private fun depth(kind: Kind) = ((percent(kind) - Navbar.SIZES.first) / 100f).let {
        if (kind == Kind.STATUS) 40.dp + 12.dp * it else 48.dp + 16.dp * it
    }

    private fun slots(kind: Kind): List<Slot> = modules.shown(kind).let { parts ->
        parts.mapIndexed { i, part -> Slot(part, kind, parts.take(i).count { it == part }) }
    }

    private data class Move(val pointer: Offset, val gripOffset: Offset, val centre: Offset, val auto: Bounds) {
        val edge get() = if (auto.contains(pointer)) Navbar.Edge.AUTO else nearestEdge(
            Offset(pointer.x / centre.x - 1f, pointer.y / centre.y - 1f),
        )
    }

    private var moving by mutableStateOf<Move?>(null)
    private var drag by mutableStateOf<Drag?>(null)
    private val strips = mutableMapOf<Kind, Bounds>()

    private val position get() = moving?.edge ?: edge
    private val target: Target?
        get() {
            val held = drag ?: return null
            val point = held.pointer
            val near = Kind.entries.filter {
                val strip = strips[it]
                it in modules.on && strip != null && strip.inflate(minOf(strip.height, strip.width) / 3).contains(point)
            }
            val kind = near.firstOrNull { strips.getValue(it).contains(point) } ?: near.firstOrNull() ?: return null
            val strip = strips.getValue(kind)
            val along = if (strip.height > strip.width) (point.y - strip.top) / strip.height else (point.x - strip.left) / strip.width
            val count = slots(kind).size + if (held.slot.kind == kind) 0 else 1
            return Target(kind, (along * count).toInt().coerceIn(0, count - 1))
        }

    private fun proposed(kind: Kind): List<Slot> {
        val held = drag?.slot ?: return slots(kind)
        val rest = (slots(kind) - held).toMutableList()
        target?.takeIf { it.kind == kind }?.let { rest.add(it.index, held) }
        return rest
    }

    private fun proposed(): BarModules =
        Kind.entries.filter { it in modules.on }.fold(modules) { all, kind -> all.with(kind, proposed(kind).map { it.part }) }

    private fun save(next: BarModules) {
        modules = next
        Navbar.setModules(context, next)
        Session.current?.barsChanged()
    }

    private fun choose(side: Navbar.Edge) {
        edge = side
        Navbar.setEdge(context, side)
        Session.current?.barsChanged()
    }

    @Composable
    private fun renderer(): BarWindow.Shown {
        val shown = remember { BarWindow.Shown(context, Rect(), preview = true) }
        DisposableEffect(shown) { onDispose { shown.close() } }
        return shown
    }

    @Composable
    fun Preview(panel: Pair<Int, Int>) {
        val (w, h) = panel
        val placed = Navbar.placed(position, w, h)
        val vertical = placed.vertical
        val margin = Navbar.dockMargin(context)
        val held = proposed()
        val statusModules = held.shown(Kind.STATUS)
        val statusHeight = if (statusModules.isEmpty()) 0 else Navbar.thicknessAt(context, Kind.STATUS, percent(Kind.STATUS))
        val length = ((if (vertical) h - statusHeight else w) - 2 * margin).coerceAtLeast(1)
        val thickness = Navbar.thicknessAt(context, Kind.NAVBAR, percent(Kind.NAVBAR))
        val rect = if (vertical) Rect(0, 0, thickness, length) else Rect(0, 0, length, thickness)
        val padding = Navbar.padding(context)
        val bar = Navbar.Bar(rect, vertical, padding)
        val status = Navbar.Bar(Rect(0, 0, w, statusHeight), vertical = false, padding, Kind.STATUS)
        val navbarModules = held.shown(Kind.NAVBAR)
        val shown = renderer()
        val alignment = when (placed) {
            Navbar.Edge.LEFT -> Alignment.CenterStart
            Navbar.Edge.RIGHT -> Alignment.CenterEnd
            Navbar.Edge.TOP -> Alignment.TopCenter
            else -> Alignment.BottomCenter
        }
        BoxWithConstraints(
            Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            val scale = constraints.maxWidth / w.toFloat()
            val inset = if (navbarModules.isEmpty()) 0 else thickness + 2 * margin
            val area = Rect(0, statusHeight, w, h).apply {
                when (placed) {
                    Navbar.Edge.LEFT -> left += inset
                    Navbar.Edge.RIGHT -> right -= inset
                    Navbar.Edge.TOP -> top += inset
                    else -> bottom -= inset
                }
            }
            HomeSketch(area, scale)
            CompositionLocalProvider(LocalBarScale provides scale) {
                with(LocalDensity.current) {
                    if (statusModules.isNotEmpty()) {
                        Box(
                            Modifier.fillMaxWidth().height((statusHeight * scale).toDp()).background(Color(Navbar.BACKGROUND))
                                .clearAndSetSemantics { contentDescription = "Status bar preview" },
                        ) {
                            shown.Modules(status, statusModules)
                            shown.ScreenCorners(Modifier.fillMaxSize())
                        }
                    }
                    if (navbarModules.isNotEmpty()) {
                        Box(Modifier.fillMaxSize().padding(top = (statusHeight * scale).toDp())) {
                            Box(
                                Modifier.align(alignment).padding((margin * scale).toDp())
                                    .size((rect.width() * scale).toDp(), (rect.height() * scale).toDp())
                                    .clip(RoundedCornerShape((Navbar.corner(thickness) * scale).toDp()))
                                    .background(Color(Navbar.BACKGROUND))
                                    .clearAndSetSemantics { contentDescription = "Navbar preview, ${placed.title}" },
                            ) { shown.Modules(bar, navbarModules) }
                        }
                    }
                }
            }
        }
    }

    /** Stand-in while the display server renders a still or the bar is being dragged. */
    @Composable
    private fun HomeSketch(area: Rect, scale: Float) {
        var revision by remember { mutableIntStateOf(0) }
        DisposableEffect(context) {
            val prefs = Profiles.prefs(context)
            val changed: () -> Unit = { revision++ }
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> changed() }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            ShortcutStore.listeners += changed
            onDispose {
                prefs.unregisterOnSharedPreferenceChangeListener(listener)
                ShortcutStore.listeners -= changed
            }
        }
        val wallpaper = remember(revision) { Wallpapers.choice(context) }
        WallpaperThumb(context, wallpaper, Modifier.fillMaxSize())
        val sides = remember(revision) { List(Prefs.SIDES) { Prefs.side(context, it) } }
        val layout = remember(revision) { Prefs.splitLayout(context) }
        val favourites = remember(revision) { ShortcutStore.all(context).take(4) }
        val pm = context.packageManager
        with(LocalDensity.current) {
            for (side in HomeBars.split(area, sides, 0, layout)) {
                val r = side.rect
                if (r.isEmpty) continue
                val icon = Prefs.panel(side.value)?.icon ?: R.drawable.ic_sl_apps
                val apps = if (side.value == Prefs.SHORTCUTS) favourites.map { it.packageName } else listOfNotNull(side.app)
                val icons = remember(apps) {
                    apps.mapNotNull { runCatching { pm.getApplicationIcon(it).toBitmap(48, 48).asImageBitmap() }.getOrNull() }
                }
                Box(
                    Modifier.offset((r.left * scale).toDp(), (r.top * scale).toDp())
                        .size((r.width() * scale).toDp(), (r.height() * scale).toDp())
                        .padding(2.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.44f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (icons.isEmpty()) {
                        Icon(painterResource(icon), null, Modifier.size(18.dp), tint = Color.White)
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.Center) {
                            icons.forEach { Image(it, null, Modifier.padding(2.dp).size(16.dp)) }
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun Editor(panel: Pair<Int, Int>) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pageMargin)) {
            Workspace(panel)
        }
    }

    /** For drawing modules at the editor's scale. */
    private fun sampleBar(vertical: Boolean) =
        Navbar.Bar(if (vertical) Rect(0, 0, 48, 600) else Rect(0, 0, 600, 48), vertical, 2)

    @Composable
    private fun Workspace(panel: Pair<Int, Int>) {
        val placed = Navbar.placed(position, panel.first, panel.second)
        val dock = Navbar.placed(edge, panel.first, panel.second)
        val navbar = Kind.NAVBAR in modules.on
        val bar =remember(placed.vertical, navbar) { sampleBar(navbar && placed.vertical) }
        val shown = renderer()
        var origin by remember { mutableStateOf(Offset.Zero) }
        val frame = RoundedCornerShape(28.dp)
        val colors = MaterialTheme.colorScheme
        val top = depth(Kind.STATUS) + 56.dp
        Box(Modifier.fillMaxWidth().onGloballyPositioned { origin = it.positionInRoot() }) {
            Column {
                Box(
                    Modifier.fillMaxWidth().height(top + 264.dp)
                        .clip(frame).background(colors.surfaceContainerHighest)
                        .border(1.dp, colors.outlineVariant, frame),
                ) {
                    Box(Modifier.fillMaxSize().padding(top = top)) { MovableBar(shown, dock, placed) }
                    Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp)) {
                        BarOrOutline(shown, vertical = false, Kind.STATUS, Modifier.fillMaxWidth().height(depth(Kind.STATUS)))
                        Box(Modifier.fillMaxWidth()) {
                            if (Kind.STATUS in modules.on) {
                                SizeHandle(Kind.STATUS, Modifier.align(Alignment.Center).size(64.dp, 48.dp), Navbar.Edge.TOP, Navbar.Edge.TOP)
                            }
                            // In line with a horizontal navbar's.
                            ShowSwitch(Kind.STATUS, vertical = false, Modifier.align(Alignment.Center).offset(x = PILL_PITCH))
                        }
                    }
                }
                if (modules.on.isNotEmpty()) Tray(shown, bar)
            }
            drag?.let { held ->
                val offset = held.pointer - origin
                val remove = held.slot.kind != null && target == null
                Column(
                    Modifier.offset { IntOffset(offset.x.roundToInt(), offset.y.roundToInt()) }
                        .offset((-52).dp, (-72).dp).width(104.dp)
                        .background(if (remove) MaterialTheme.colorScheme.error else Color(Navbar.BACKGROUND), RoundedCornerShape(16.dp))
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Sample(shown, bar, held.slot.part, Modifier.fillMaxWidth().height(32.dp))
                    Text(if (remove) "Remove" else held.slot.part.title, color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }

    @Composable
    private fun BarOrOutline(shown: BarWindow.Shown, vertical: Boolean, kind: Kind, modifier: Modifier) {
        if (kind in modules.on) {
            Strip(shown, remember(vertical) { sampleBar(vertical) }, kind, modifier)
        } else {
            val color = MaterialTheme.colorScheme.outline
            Box(modifier.dashedOutline(color, 20.dp), contentAlignment = Alignment.Center) {
                Text(kind.title, Modifier.rotate(if (vertical) 90f else 0f), color = color, softWrap = false, overflow = TextOverflow.Visible)
            }
        }
    }

    @Composable
    private fun ShowSwitch(kind: Kind, vertical: Boolean, modifier: Modifier) {
        val on = kind in modules.on
        val colors = MaterialTheme.colorScheme
        val shape = RoundedCornerShape(18.dp)
        val slide by animateFloatAsState(if (on) 1f else -1f, label = "show")
        val track by animateColorAsState(if (on) colors.tertiary else colors.surfaceContainerHighest, label = "track")
        val edge by animateColorAsState(if (on) colors.tertiary else colors.outline, label = "edge")
        val thumb by animateColorAsState(if (on) colors.onTertiary else colors.outline, label = "thumb")
        Box(
            modifier.then(if (vertical) Modifier.size(48.dp, 64.dp) else Modifier.size(64.dp, 48.dp))
                .toggleable(on, role = Role.Switch) { save(modules.turned(kind, it)) }
                .semantics { contentDescription = "Show ${kind.title.lowercase()}" },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                (if (vertical) Modifier.size(36.dp, 64.dp) else Modifier.size(64.dp, 36.dp))
                    .background(track, shape).border(2.dp, edge, shape),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.offset {
                        val by = (14.dp.toPx() * slide).roundToInt()
                        if (vertical) IntOffset(0, -by) else IntOffset(by, 0)
                    }.size(28.dp).background(thumb, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(if (on) R.drawable.ic_sl_tick else R.drawable.ic_sl_close), null, Modifier.size(20.dp),
                        tint = if (on) colors.tertiary else colors.surfaceContainerHighest,
                    )
                }
            }
        }
    }

    @Composable
    private fun MovableBar(shown: BarWindow.Shown, dock: Navbar.Edge, placed: Navbar.Edge) {
        val haptic = LocalHapticFeedback.current
        val depth = depth(Kind.NAVBAR)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val centre = Offset(constraints.maxWidth / 2f, constraints.maxHeight / 2f)
            val grip = with(LocalDensity.current) { (depth + 32.dp).toPx() }
            val reach = Offset((centre.x - grip).coerceAtLeast(1f), (centre.y - grip).coerceAtLeast(1f))
            var selection by remember { mutableIntStateOf(0) }
            fun select(side: Navbar.Edge) {
                choose(side)
                selection++
            }
            val pulse = remember { Animatable(0f) }
            val motion = MaterialTheme.motionScheme
            LaunchedEffect(selection, moving != null) {
                if (selection == 0 || moving != null) {
                    pulse.snapTo(0f)
                } else {
                    pulse.snapTo(0.6f)
                    pulse.animateTo(1f, motion.fastEffectsSpec())
                    delay(350)
                    pulse.animateTo(0f, motion.slowEffectsSpec())
                }
            }
            val autoWidth = 144.dp
            val autoHeight = 64.dp
            val auto = with(LocalDensity.current) {
                val extent = Offset(autoWidth.toPx(), autoHeight.toPx()) / 2f
                Bounds(centre - extent, centre + extent)
            }
            val offset = moving?.let { it.pointer + it.gripOffset - centre }
            val destination = when {
                offset == null -> dock.normal
                position == Navbar.Edge.AUTO -> placed.normal
                else -> Offset((offset.x / reach.x).coerceIn(-1f, 1f), (offset.y / reach.y).coerceIn(-1f, 1f))
            }
            val point by animateOffsetAsState(
                destination,
                if (moving == null) motion.defaultSpatialSpec() else snap(),
                label = "navbar position",
            )
            val handle = centre + Offset(point.x * reach.x, point.y * reach.y)
            val half = with(LocalDensity.current) { depth.toPx() / 2 }
            val mid = handle + placed.normal * (grip - half - with(LocalDensity.current) { 8.dp.toPx() })
            val vertical = placed.vertical
            val width = if (vertical) depth else maxWidth - 16.dp
            val height = if (vertical) maxHeight - 16.dp else depth
            val corner = with(LocalDensity.current) {
                Offset(
                    if (vertical) mid.x - half else 8.dp.toPx(),
                    if (vertical) 8.dp.toPx() else mid.y - half,
                ).round()
            }
            BarOrOutline(shown, vertical, Kind.NAVBAR, Modifier.offset { corner }.size(width, height))
            val confirming = moving == null && pulse.value > 0f
            for (side in Navbar.Edge.entries) {
                if (side == Navbar.Edge.AUTO) continue
                if (moving == null && (!confirming || side != edge)) continue
                val edgeVertical = side.vertical
                val placeholderWidth = if (edgeVertical) depth else maxWidth - 16.dp
                val placeholderHeight = if (edgeVertical) maxHeight - 16.dp else depth
                val placeholderAlign = when (side) {
                    Navbar.Edge.LEFT -> Alignment.CenterStart
                    Navbar.Edge.RIGHT -> Alignment.CenterEnd
                    Navbar.Edge.TOP -> Alignment.TopCenter
                    else -> Alignment.BottomCenter
                }
                val edgeAlpha = when {
                    confirming -> pulse.value
                    side == position -> 0.65f
                    else -> 0.28f
                }
                Box(
                    Modifier.align(placeholderAlign).padding(8.dp)
                        .size(placeholderWidth, placeholderHeight)
                        .border(if (confirming) 4.dp else 2.dp, MaterialTheme.colorScheme.primary.copy(alpha = edgeAlpha), RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = edgeAlpha * 0.2f), RoundedCornerShape(20.dp)),
                )
            }
            val handleHalf = with(LocalDensity.current) {
                if (vertical) Offset(24.dp.toPx(), 32.dp.toPx()) else Offset(32.dp.toPx(), 24.dp.toPx())
            }
            val pitch = with(LocalDensity.current) { PILL_PITCH.toPx() }
            val along = if (vertical) Offset(0f, pitch) else Offset(pitch, 0f)
            ShowSwitch(Kind.NAVBAR, vertical, Modifier.offset { (handle + along - handleHalf).round() })
            if (Kind.NAVBAR !in modules.on) return@BoxWithConstraints
            val target = if (vertical) Modifier.size(48.dp, 64.dp) else Modifier.size(64.dp, 48.dp)
            val gripOrigin by rememberUpdatedState(handle - along - handleHalf)
            var picking by remember { mutableStateOf(false) }
            Box(
                Modifier.offset { (handle - along - handleHalf).round() }.then(target)
                    .semantics {
                        contentDescription = "Navbar position"
                        stateDescription = if (position == Navbar.Edge.AUTO) "Auto, ${placed.title}" else position.title
                    }
                    .clickable { picking = true }
                    .pointerInput(centre, auto, dock, reach) {
                        val dockOffset = Offset(dock.normal.x * reach.x, dock.normal.y * reach.y)
                        detectDragGestures(
                            onDragStart = {
                                selection = 0
                                val pointer = gripOrigin + it
                                moving = Move(pointer, centre + dockOffset - pointer, centre, auto)
                            },
                            onDragEnd = {
                                moving?.let { select(it.edge) }
                                moving = null
                            },
                            onDragCancel = { moving = null },
                        ) { change, delta ->
                            change.consume()
                            val from = moving ?: return@detectDragGestures
                            val next = from.copy(pointer = from.pointer + delta)
                            if (next.edge != from.edge) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            moving = next
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                MoveGrip(placed)
                DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
                    Navbar.Edge.entries.forEach { side ->
                        DropdownMenuItem(
                            text = { Text(side.title) },
                            trailingIcon = {
                                if (edge == side) Icon(painterResource(R.drawable.ic_sl_check), "Selected")
                            },
                            onClick = {
                                picking = false
                                select(side)
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Reset position and size") },
                        onClick = {
                            picking = false
                            applySize(Kind.NAVBAR, 100)
                            select(Navbar.Edge.BOTTOM)
                        },
                    )
                }
            }
            SizeHandle(Kind.NAVBAR, Modifier.offset { (handle - handleHalf).round() }.then(target), dock, placed)
            if (moving != null || (confirming && edge == Navbar.Edge.AUTO)) {
                val selected = position == Navbar.Edge.AUTO
                val colors = MaterialTheme.colorScheme
                val shape = RoundedCornerShape(20.dp)
                Box(
                    Modifier.align(Alignment.Center).size(autoWidth, autoHeight)
                        .graphicsLayer {
                            if (confirming) {
                                alpha = pulse.value
                                scaleX = 0.94f + 0.12f * pulse.value
                                scaleY = scaleX
                            }
                        }
                        .background(if (selected) colors.primary else colors.surfaceContainer, shape)
                        .border(2.dp, colors.primary, shape),
                    contentAlignment = Alignment.Center,
                ) {
                    val tint = if (selected) colors.onPrimary else colors.primary
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_sl_bar_auto), null, Modifier.size(20.dp), tint = tint)
                        Text(
                            if (selected) "Auto · ${placed.title}" else Navbar.Edge.AUTO.title,
                            color = tint,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun Pill(vertical: Boolean, color: Color, content: @Composable () -> Unit) {
        val shape = RoundedCornerShape(18.dp)
        if (vertical) {
            Column(
                Modifier.requiredSize(36.dp, 64.dp).background(color, shape),
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { content() }
        } else {
            Row(
                Modifier.requiredSize(64.dp, 36.dp).background(color, shape),
                horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) { content() }
        }
    }

    @Composable
    private fun MoveGrip(side: Navbar.Edge) {
        val colors = MaterialTheme.colorScheme
        Pill(side.vertical, colors.primary) {
            val size = Modifier.size(22.dp)
            Icon(painterResource(R.drawable.ic_sl_move), null, size, tint = colors.onPrimary)
            if (position == Navbar.Edge.AUTO) {
                Icon(painterResource(R.drawable.ic_sl_bar_auto), null, size, tint = colors.onPrimary)
            } else {
                // Drawn with its bar at the bottom.
                val angle = when (side) {
                    Navbar.Edge.TOP -> 180f
                    Navbar.Edge.LEFT -> 90f
                    Navbar.Edge.RIGHT -> -90f
                    else -> 0f
                }
                Icon(painterResource(R.drawable.ic_sl_bar_edge), null, size.rotate(angle), tint = colors.onPrimary)
            }
        }
    }

    @Composable
    private fun SizeGrip(vertical: Boolean, ratio: String) {
        val colors = MaterialTheme.colorScheme
        Pill(vertical, colors.tertiary) {
            Icon(
                painterResource(R.drawable.ic_sl_vertical_resize), null,
                Modifier.size(20.dp).rotate(if (vertical) 90f else 0f), tint = colors.onTertiary,
            )
            Text(
                ratio, Modifier.clearAndSetSemantics {}, color = colors.onTertiary,
                style = MaterialTheme.typography.labelMedium, softWrap = false,
            )
        }
    }

    private fun applySize(kind: Kind, value: Int) {
        percents[kind] = value
        Navbar.setSize(context, kind, value)
        Session.current?.barsChanged()
    }

    @Composable
    private fun SizeHandle(kind: Kind, modifier: Modifier, dock: Navbar.Edge, placed: Navbar.Edge) {
        val haptic = LocalHapticFeedback.current
        val percent = percent(kind)
        var open by remember { mutableStateOf(false) }
        val ratio = "${scaleMultiplier(percent)}×"
        Box(
            modifier
                .semantics {
                    contentDescription = "Resize ${kind.title.lowercase()}"
                    stateDescription = ratio
                }
                .clickable(onClickLabel = "Edit ${kind.title.lowercase()} size") { open = true }
                .pointerInput(dock) {
                    val step = Navbar.SIZE_STEP
                    val pitch = 12.dp.toPx()
                    var start = percent(kind)
                    var distance = 0f
                    detectDragGestures(
                        onDragStart = {
                            start = percent(kind)
                            distance = 0f
                        },
                        onDragCancel = { percents[kind] = start },
                        onDragEnd = { if (start != percent(kind)) applySize(kind, percent(kind)) },
                    ) { change, delta ->
                        change.consume()
                        distance -= delta.x * dock.normal.x + delta.y * dock.normal.y
                        val next = ((start.toFloat() / step + distance / pitch).roundToInt() * step).coerceIn(Navbar.SIZES)
                        if (next != percent(kind)) {
                            percents[kind] = next
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            SizeGrip(placed.vertical, ratio)
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    val min = scaleMultiplier(Navbar.SIZES.first)
                    val max = scaleMultiplier(Navbar.SIZES.last)
                    Text("${kind.title} size · $min–${max}×", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(bottom = 8.dp))
                    ScaleField(percent, Navbar.SIZES, Navbar.SIZE_STEP, { applySize(kind, it) })
                }
            }
        }
    }

    @Composable
    private fun Modifier.lift(slot: Slot): Modifier {
        var origin by remember(slot) { mutableStateOf(Offset.Zero) }
        val haptic = LocalHapticFeedback.current
        return onGloballyPositioned { origin = it.positionInRoot() }.pointerInput(slot) {
            detectDragGestures(
                onDragStart = {
                    drag = Drag(slot, origin + it)
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                },
                onDragCancel = { drag = null },
                onDragEnd = {
                    val next = proposed()
                    drag = null
                    if (next != modules) save(next)
                },
            ) { change, _ ->
                change.consume()
                drag = Drag(slot, origin + change.position)
            }
        }
    }

    @Composable
    private fun Strip(shown: BarWindow.Shown, bar: Navbar.Bar, kind: Kind, modifier: Modifier) {
        val vertical = bar.vertical
        val active = drag?.slot
        val slots = slots(kind)
        val preview = proposed(kind)
        Box(
            modifier.clip(RoundedCornerShape(20.dp)).background(Color(Navbar.BACKGROUND))
                .onGloballyPositioned { strips[kind] = Bounds(it.positionInRoot(), it.size.toSize()) },
            contentAlignment = Alignment.Center,
        ) {
            if (preview.isEmpty()) Text("Drop here", Modifier.rotate(if (vertical) 90f else 0f), color = Color.White)
            Cells(vertical, preview.size) { i, tile ->
                val slot = preview[i]
                // Concentric with the strip's corners.
                val frame = RoundedCornerShape(16.dp)
                val framed = tile.padding(4.dp)
                when {
                    slot == active -> Box(framed.border(2.dp, MaterialTheme.colorScheme.inversePrimary, frame))
                    slot.part == Navbar.Part.SPACER -> Box(framed.border(1.dp, MODULE_FRAME, frame))
                    else -> Sample(shown, bar, slot.part, framed.border(1.dp, MODULE_FRAME, frame).padding(2.dp))
                }
            }
            // Keep the touch targets still as the preview makes room.
            Cells(vertical, slots.size) { i, tile ->
                val slot = slots[i]
                key(slot) {
                    Box(
                        tile.lift(slot).semantics {
                            contentDescription = slot.part.title
                            customActions = buildList {
                                fun keep(on: BarModules, next: List<Slot>) = on.with(kind, next.map { it.part })
                                fun move(to: Int) = save(keep(modules, slots.toMutableList().apply { add(to, removeAt(i)) }))
                                add(CustomAccessibilityAction("Remove") { save(keep(modules, slots - slot)); true })
                                if (i > 0) add(CustomAccessibilityAction("Move earlier") { move(i - 1); true })
                                if (i < slots.lastIndex) add(CustomAccessibilityAction("Move later") { move(i + 1); true })
                                for (other in modules.on - kind) {
                                    add(CustomAccessibilityAction("Move to ${other.title.lowercase()}") {
                                        save(keep(modules, slots - slot).let { it.with(other, it.shown(other) + slot.part) })
                                        true
                                    })
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    @Composable
    private fun Cells(vertical: Boolean, count: Int, cell: @Composable (Int, Modifier) -> Unit) {
        if (vertical) {
            Column(Modifier.fillMaxSize()) {
                repeat(count) { cell(it, Modifier.weight(1f).fillMaxWidth()) }
            }
        } else {
            Row(Modifier.fillMaxSize()) {
                repeat(count) { cell(it, Modifier.weight(1f).fillMaxHeight()) }
            }
        }
    }

    @Composable
    private fun Tray(shown: BarWindow.Shown, bar: Navbar.Bar) {
        val columns = 3
        Heading("Modules", "Drag to rearrange, remove, or add modules", Modifier.padding(top = 24.dp)) {
            ResetButton {
                save(modules.copy(held = BarModules.DEFAULT.mapValues { (_, parts) -> parts.filter { it.offered(context) } }))
            }
        }
        val parts = modules.available().filter { it.offered(context) }
        val into = if (Kind.NAVBAR in modules.on) Kind.NAVBAR else Kind.STATUS
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in parts.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (part in row) {
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .lift(Slot(part)).clickable { save(modules.with(into, modules.shown(into) + part)) }.padding(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(8.dp)).background(Color(Navbar.BACKGROUND))) {
                                Sample(shown, bar, part, Modifier.fillMaxSize().padding(end = 16.dp))
                                Icon(
                                    painterResource(R.drawable.ic_sl_add), "Add",
                                    Modifier.align(Alignment.CenterEnd).padding(end = 4.dp).size(14.dp), tint = Color.White,
                                )
                            }
                            val title = when (part) {
                                Navbar.Part.BUTTONS -> "Navigation"
                                Navbar.Part.TEMPERATURE -> "Temperature"
                                Navbar.Part.SIGNAL -> "Signal"
                                Navbar.Part.BATTERY -> "Battery"
                                else -> part.title
                            }
                            Text(title, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    repeat(columns - row.size) { Box(Modifier.weight(1f)) }
                }
            }
        }
    }

    @Composable
    private fun Sample(shown: BarWindow.Shown, bar: Navbar.Bar, part: Navbar.Part, modifier: Modifier) {
        BoxWithConstraints(modifier.clip(RoundedCornerShape(8.dp)).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            val (width, height) = when (part) {
                Navbar.Part.BUTTONS, Navbar.Part.TASKBAR -> if (bar.vertical) 48f to 126f else 126f to 48f
                Navbar.Part.BATTERY, Navbar.Part.SIGNAL -> 94f to 48f
                else -> 72f to 48f
            }
            val scale = minOf(constraints.maxWidth / width, constraints.maxHeight / height)
            if (part == Navbar.Part.SPACER) {
                Box(Modifier.fillMaxSize().padding(8.dp).border(1.dp, Color.Gray, RoundedCornerShape(8.dp)))
            } else if (part == Navbar.Part.TASKBAR && remember { ShortcutStore.all(context).isEmpty() }) {
                Icon(painterResource(R.drawable.ic_sl_shortcuts), null, tint = Color.White)
            } else if (part == Navbar.Part.TEMPERATURE && shown.temperature == null) {
                Icon(painterResource(R.drawable.ic_sl_thermometer), null, tint = Color.White)
            } else {
                CompositionLocalProvider(LocalBarScale provides scale) { shown.Module(bar, part) }
            }
        }
    }

}
