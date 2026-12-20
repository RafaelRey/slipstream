package io.github.cfraz89.slipstream

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import io.github.cfraz89.slipstream.ui.R as UiR
import kotlin.math.roundToInt
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.Prefs
import io.github.cfraz89.slipstream.launcher.ShortcutStore
import io.github.cfraz89.slipstream.launcher.SplitLayout
import io.github.cfraz89.slipstream.launcher.WidgetSetting
import androidx.compose.runtime.key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.stringResource
import io.github.cfraz89.slipstream.launcher.Wallpapers
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Composable
fun LauncherCard(context: Context, onChange: () -> Unit) {
    Variant.homeAppToLayout(context)
    Heading("Layout")
    HeadingNote("Tap a side to change it, drag between them to resize")
    var sides by remember { mutableStateOf(List(Prefs.SIDES) { Prefs.side(context, it) }) }
    LayoutCard(context, sides) { sides = it }
    Heading("Wallpaper")
    SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
        WallpaperRow(context, onChange)
    }
}

/** Home's sides to tap and resize, with its orientations along the top and left. */
@Composable
private fun LayoutCard(context: Context, sides: List<String?>, onSides: (List<String?>) -> Unit) {
    var layout by remember { mutableStateOf(Prefs.splitLayout(context)) }
    var picking by rememberSaveable { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Prefs.Panel?>(null) }
    editing?.let { panel ->
        AlertDialog(
            onDismissRequest = { editing = null },
            confirmButton = { TextButton({ editing = null }) { Text("Done") } },
            title = { Text(stringResource(panel.label)) },
            text = { WidgetSettingsList(context, panel) },
        )
    }
    val relayout = { Thread({ HomeBars.current?.relayout?.invoke() }, "slipstream-split").start() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val value = it.data?.getStringExtra(AppPickerActivity.EXTRA_PACKAGE) ?: return@rememberLauncherForActivityResult
        Prefs.setSide(context, picking, value)
        onSides(List(Prefs.SIDES) { i -> Prefs.side(context, i) })
        relayout()
    }
    val widgets = Prefs.PANELS
    fun choose(chosen: SplitLayout) {
        if (chosen == layout) return
        layout = chosen
        Prefs.setSplitLayout(context, chosen)
        relayout()
    }
    SectionCard(MaterialTheme.colorScheme.surfaceContainer, padding = PaddingValues(16.dp)) {
        val aspect = remember {
            headUnitScreen(context, Profiles.currentId(context))?.let { (w, h) -> w / h.toFloat() } ?: SKETCH_ASPECT
        }
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val height = minOf((maxWidth - RULE - RULE_GAP) / aspect, LAYOUT_MAX_HEIGHT)
            val width = height * aspect
            Column(verticalArrangement = Arrangement.spacedBy(RULE_GAP)) {
                Row(horizontalArrangement = Arrangement.spacedBy(RULE_GAP)) {
                    Orientation(UiR.drawable.ic_sl_rotate, "Auto", layout.stacked == null, Modifier.size(RULE)) {
                        choose(layout.copy(stacked = null))
                    }
                    Orientation(UiR.drawable.ic_sl_split_side, "Horizontal", layout.stacked == false, Modifier.width(width).height(RULE)) {
                        choose(layout.copy(stacked = false))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(RULE_GAP)) {
                    Orientation(UiR.drawable.ic_sl_split_stacked, "Vertical", layout.stacked == true, Modifier.width(RULE).height(height)) {
                        choose(layout.copy(stacked = true))
                    }
                    LayoutPreview(layout, sides, Modifier.size(width, height), { choose(layout.copy(share = it)) }, { editing = it }) { side ->
                        picking = side
                        pick.launch(
                            Profiles.editing(context, Intent(context, AppPickerActivity::class.java))
                                .putExtra(AppPickerActivity.EXTRA_CURRENT, sides[side])
                                .putExtra(AppPickerActivity.EXTRA_TITLE, "Choose a widget or app")
                                .putExtra(AppPickerActivity.EXTRA_WIDGETS, widgets.map { it.value }.toTypedArray())
                                .putExtra(AppPickerActivity.EXTRA_WIDGET_LABELS, widgets.map { context.getString(it.label) }.toTypedArray())
                                .putExtra(AppPickerActivity.EXTRA_WIDGET_ICONS, widgets.map { it.icon }.toIntArray())
                                .putExtra(
                                    AppPickerActivity.EXTRA_FAVOURITES,
                                    ShortcutStore.all(context).map { it.packageName }.distinct().toTypedArray(),
                                ),
                        )
                    }
                }
            }
        }
    }
}

private val RULE = 36.dp
private val RULE_GAP = 6.dp
private val HANDLE_TOUCH = 32.dp

@Composable
private fun Orientation(icon: Int, label: String, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(if (chosen) colors.primary else colors.surfaceContainerHighest, label = "rule")
    val content by animateColorAsState(if (chosen) colors.onPrimary else colors.onSurfaceVariant, label = "rule label")
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(background)
            .selectable(chosen, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), label, Modifier.size(20.dp), tint = content)
    }
}

/**
 * Home on a landscape screen, each of [layout]'s sides showing what's on it, with a handle between
 * them stepping through [SplitLayout.SHARES].
 */
@Composable
private fun LayoutPreview(
    layout: SplitLayout,
    sides: List<String?>,
    modifier: Modifier,
    onResize: (Float) -> Unit,
    onEdit: (Prefs.Panel) -> Unit,
    onPick: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    // The handle's unstepped share while held.
    var dragging by remember { mutableStateOf<Float?>(null) }
    val step = dragging?.let(SplitLayout::nearest) ?: layout.share
    val share by animateFloatAsState(step, spring(stiffness = Spring.StiffnessMediumLow), label = "share")
    val current by rememberUpdatedState(layout.share)
    val resize by rememberUpdatedState(onResize)
    BoxWithConstraints(modifier.clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainerHighest)) {
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val density = LocalDensity.current
        for (side in HomeBars.split(Rect(0, 0, w, h), sides, 0, layout.copy(share = share))) {
            val r = side.rect
            if (r.width() <= 0 || r.height() <= 0) continue
            val bounds = with(density) {
                Modifier.offset(r.left.toDp(), r.top.toDp()).size(r.width().toDp(), r.height().toDp())
            }
            val fill = if (side.value == null) {
                Modifier.dashedOutline(colors.outline, 12.dp)
            } else {
                Modifier.background(colors.secondaryContainer)
            }
            Box(bounds.clip(RoundedCornerShape(12.dp)).then(fill).clickable { onPick(side.index) }) {
                Column(
                    Modifier.fillMaxSize().padding(8.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) { SideContent(side.value) }
                Prefs.panel(side.value)?.takeIf { it.settings.isNotEmpty() }?.let { panel ->
                    FilledTonalIconButton({ onEdit(panel) }, Modifier.align(Alignment.TopEnd).padding(4.dp).size(36.dp)) {
                        Icon(painterResource(UiR.drawable.ic_sl_edit), "Edit ${stringResource(panel.label)}", Modifier.size(18.dp))
                    }
                }
            }
        }
        val wide = layout.stacked?.not() ?: (w >= h)
        val length = if (wide) w else h
        val touch = with(density) { HANDLE_TOUCH.roundToPx() }
        val start = (share * length - touch / 2f).roundToInt().coerceIn(0, length - touch)
        val held = dragging != null
        val grip by animateColorAsState(if (held) colors.primary else colors.onSurfaceVariant, label = "grip")
        val marks by animateFloatAsState(if (held) 1f else 0f, label = "marks")
        // Where the handle can stop, while it's held.
        if (marks > 0f) {
            Canvas(Modifier.fillMaxSize().alpha(marks)) {
                val stroke = 2.dp.toPx()
                for (s in SplitLayout.SHARES) {
                    val at = (s * length).coerceIn(touch / 2f, length - touch / 2f)
                    val color = if (s == step) colors.primary else colors.onSurface.copy(alpha = 0.5f)
                    val width = if (s == step) stroke * 2 else stroke
                    if (wide) {
                        drawLine(color, Offset(at, 0f), Offset(at, size.height), width, StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(stroke * 3, stroke * 3)))
                    } else {
                        drawLine(color, Offset(0f, at), Offset(size.width, at), width, StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(stroke * 3, stroke * 3)))
                    }
                }
            }
        }
        Box(
            Modifier
                .offset { if (wide) IntOffset(start, 0) else IntOffset(0, start) }
                .then(if (wide) Modifier.width(HANDLE_TOUCH).fillMaxHeight() else Modifier.height(HANDLE_TOUCH).fillMaxWidth())
                .pointerInput(wide, length) {
                    detectDragGestures(
                        onDragStart = { dragging = current },
                        onDragEnd = {
                            dragging?.let { resize(SplitLayout.nearest(it)) }
                            dragging = null
                        },
                        onDragCancel = { dragging = null },
                    ) { change, amount ->
                        change.consume()
                        val from = dragging ?: return@detectDragGestures
                        val to = (from + (if (wide) amount.x else amount.y) / length).coerceIn(0f, 1f)
                        if (SplitLayout.nearest(to) != SplitLayout.nearest(from)) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        dragging = to
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(if (wide) 6.dp else 40.dp, if (wide) 40.dp else 6.dp)
                    .background(grip, CircleShape),
            )
        }
    }
}

/** Shorter than this, a side shows just its icon. */
@Composable
private fun ColumnScope.SideContent(value: String?) {
    val context = LocalContext.current
    val pm = context.packageManager
    val colors = MaterialTheme.colorScheme
    val panel = Prefs.panel(value)
    val app = remember(value) {
        value?.takeIf { panel == null }?.let { runCatching { pm.getApplicationInfo(it, 0) }.getOrNull() }
    }
    when {
        panel != null -> GlyphBadge(panel.icon)
        app != null -> PictureBadge(remember(app) { app.loadIcon(pm) })
        else -> Icon(painterResource(UiR.drawable.ic_sl_add), null, Modifier.size(32.dp), tint = colors.primary)
    }
    Spacer(Modifier.height(6.dp))
    val style = MaterialTheme.typography.labelLarge
    BasicText(
        when {
            panel != null -> context.getString(panel.label)
            app != null -> remember(app) { app.loadLabel(pm).toString() }
            else -> "Add"
        },
        Modifier.weight(1f, fill = false),
        style = style.copy(
            color = if (value == null) colors.primary else colors.onSecondaryContainer,
            textAlign = TextAlign.Center,
        ),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        autoSize = TextAutoSize.StepBased(LABEL_MIN, style.fontSize),
    )
}

private val LABEL_MIN = 8.sp

/** A dashed border inside the bounds, rounded to [corner]. */
private fun Modifier.dashedOutline(color: Color, corner: Dp) = drawBehind {
    val stroke = 1.5.dp.toPx()
    val dash = 6.dp.toPx()
    drawRoundRect(
        color,
        topLeft = Offset(stroke / 2, stroke / 2),
        size = Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius(corner.toPx() - stroke / 2),
        style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash / 1.5f))),
    )
}

/**
 * Labelled mini screens, outlined when [chosen]: a landscape one, or with [auto] a portrait one
 * beside it. [draw] fills in each, given whether it's portrait.
 */
@Composable
fun Sketch(
    label: String,
    chosen: Boolean,
    auto: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    draw: DrawScope.(Rect, Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.clip(RoundedCornerShape(12.dp))
            .background(if (chosen) colors.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick).padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(SKETCH_ASPECT)) {
            val w = size.width
            val h = size.height
            val screens = if (auto) {
                val gap = w * 0.06f
                val portrait = h * 0.6f
                val landscape = w - portrait - gap
                val tall = landscape / SKETCH_ASPECT
                listOf(
                    Rect(0, ((h - tall) / 2).toInt(), landscape.toInt(), ((h + tall) / 2).toInt()),
                    Rect((w - portrait).toInt(), 0, w.toInt(), h.toInt()),
                )
            } else {
                listOf(Rect(0, 0, w.toInt(), h.toInt()))
            }
            val outline = 2.dp.toPx()
            for (screen in screens) {
                fill(screen, colors.surfaceContainerHighest)
                if (chosen) {
                    val half = outline / 2
                    drawRoundRect(
                        colors.primary, Offset(screen.left + half, screen.top + half),
                        Size(screen.width() - outline, screen.height() - outline),
                        CornerRadius(sketchCorner() - half), style = Stroke(outline),
                    )
                }
                draw(screen, screen.height() > screen.width())
            }
        }
        Text(
            label,
            Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (chosen) colors.primary else colors.onSurfaceVariant,
        )
    }
}

private fun DrawScope.sketchCorner() = size.height * 0.06f

fun DrawScope.fill(r: Rect, color: Color) = drawRoundRect(
    color, Offset(r.left.toFloat(), r.top.toFloat()), Size(r.width().toFloat(), r.height().toFloat()), CornerRadius(sketchCorner()),
)

/** [panel]'s settings, as its edit button on home shows them. */
@Composable
private fun WidgetSettingsList(context: Context, panel: Prefs.Panel) {
    // Bumped on a change, as settings are read straight from prefs.
    var changes by remember { mutableIntStateOf(0) }
    Column {
        key(changes) {
            for (setting in panel.settings) {
                when (setting) {
                    is WidgetSetting.Toggle -> {
                        val on = setting.on(context)
                        ListItem(
                            checked = on,
                            onCheckedChange = { setting.set(context, it); changes++ },
                            trailingContent = { RowSwitch(on) },
                            colors = ListItemDefaults.onCard(),
                        ) { Text(setting.title) }
                    }
                }
            }
        }
    }
}

/** Width over height, like most head units. */
private const val SKETCH_ASPECT = 1.8f
private val LAYOUT_MAX_HEIGHT = 360.dp

private val WALLPAPERS = listOf(
    Wallpapers.PHONE to "The phone's wallpaper",
    Wallpapers.PHOTO to "A photo",
)

@Composable
private fun WallpaperRow(context: Context, onChange: () -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val choice = Wallpapers.choice(context)
    // The system photo picker needs no storage permission.
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val uri = it.data?.data
        if (it.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        Thread({
            Wallpapers.savePhoto(context, uri)
            (context as? Activity)?.runOnUiThread(onChange)
        }, "slipstream-photo").start()
    }
    val shown = WALLPAPERS.firstOrNull { it.first == choice }?.second
    ListItem(
        onClick = { choosing = true },
        leadingContent = { GlyphBadge(io.github.cfraz89.slipstream.ui.R.drawable.ic_sl_screen) },
        supportingContent = shown?.let { { Text(it) } },
        trailingContent = { Chevron() },
        colors = ListItemDefaults.onCard(),
    ) { Text("Wallpaper") }
    if (choosing) {
        ChoiceDialog("Wallpaper", WALLPAPERS.map { it.second }, WALLPAPERS.indexOfFirst { it.first == choice }, { choosing = false }) {
            choosing = false
            val picked = WALLPAPERS[it].first
            if (picked == Wallpapers.PHOTO) {
                photo.launch(Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"))
            } else {
                Wallpapers.choose(context, picked)
                onChange()
            }
        }
    }
}
