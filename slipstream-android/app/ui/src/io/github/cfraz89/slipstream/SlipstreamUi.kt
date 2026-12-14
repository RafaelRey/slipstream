package io.github.cfraz89.slipstream

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.cfraz89.slipstream.ui.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Colours from ui/res/values/colors.xml and values-night. */
@Composable
fun SlipstreamTheme(content: @Composable () -> Unit) {
    val primary = colorResource(R.color.sl_primary)
    val onPrimary = colorResource(R.color.sl_on_primary)
    val primaryContainer = colorResource(R.color.sl_primary_container)
    val onPrimaryContainer = colorResource(R.color.sl_on_primary_container)
    val tertiary = colorResource(R.color.sl_tertiary)
    val onTertiary = colorResource(R.color.sl_on_tertiary)
    val tertiaryContainer = colorResource(R.color.sl_tertiary_container)
    val onTertiaryContainer = colorResource(R.color.sl_on_tertiary_container)
    val surface = colorResource(R.color.sl_surface)
    val onSurface = colorResource(R.color.sl_on_surface)
    val onSurfaceVariant = colorResource(R.color.sl_on_surface_variant)
    val outline = colorResource(R.color.sl_outline)
    val outlineVariant = colorResource(R.color.sl_outline_variant)
    val container = colorResource(R.color.sl_surface_container)
    val containerHigh = colorResource(R.color.sl_surface_container_high)
    val containerHighest = colorResource(R.color.sl_surface_container_highest)
    val base = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
    MaterialTheme(
        colorScheme = base.copy(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            tertiary = tertiary,
            onTertiary = onTertiary,
            tertiaryContainer = tertiaryContainer,
            onTertiaryContainer = onTertiaryContainer,
            background = surface,
            surface = surface,
            onBackground = onSurface,
            onSurface = onSurface,
            onSurfaceVariant = onSurfaceVariant,
            outline = outline,
            outlineVariant = outlineVariant,
            surfaceContainer = container,
            surfaceContainerHigh = containerHigh,
            surfaceContainerHighest = containerHighest,
        ),
        content = content,
    )
}

/** Edge to edge, padded clear of system bars, cutout and IME. */
@Composable
fun Page(
    topBar: @Composable () -> Unit,
    scroll: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    // Surface also sets the content colour.
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            topBar()
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(scroll)
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                content = content,
            )
        }
    }
}

class Help(val title: String, val why: String, val steps: List<String>, val warning: String? = null)

@Composable
fun HelpScreen(help: Help, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Page({ TopBar(help.title, onClose) }) {
            Text(
                help.why,
                fontSize = 16.sp,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            )
            SectionCard(
                MaterialTheme.colorScheme.surfaceContainer,
                padding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp),
            ) {
                help.steps.forEachIndexed { index, step ->
                    Row(Modifier.padding(top = if (index == 0) 0.dp else 14.dp)) {
                        Text(
                            "${index + 1}",
                            color = MaterialTheme.colorScheme.onTertiary,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .size(22.dp)
                                .background(MaterialTheme.colorScheme.tertiary, CircleShape)
                                .wrapContentSize(Alignment.Center),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(step, fontSize = 15.sp)
                    }
                }
            }
            help.warning?.let { warning ->
                SectionCard(
                    MaterialTheme.colorScheme.errorContainer,
                    Modifier.padding(top = 12.dp),
                    padding = PaddingValues(16.dp),
                ) {
                    Row {
                        Icon(
                            painterResource(R.drawable.ic_sl_warning), contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(warning, color = MaterialTheme.colorScheme.onErrorContainer, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}

/** [label] in a tooltip on long press. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Tooltipped(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        content = content,
    )
}

/** Insets are left to the page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopBar(title: String, onBack: () -> Unit, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = {
            Column {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        },
        navigationIcon = {
            Tooltipped("Back") {
                IconButton(onClick = onBack) {
                    Icon(painterResource(R.drawable.ic_sl_arrow_back), contentDescription = "Back")
                }
            }
        },
        actions = actions,
        windowInsets = WindowInsets(0),
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
    )
}

@Composable
fun Heading(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.tertiary,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}

/** Goes under a [Heading]. */
@Composable
fun HeadingNote(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 14.sp,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 8.dp),
    )
}

@Composable
fun SectionCard(
    color: Color,
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(vertical = 4.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(color)
            .padding(padding),
        content = content,
    )
}

sealed interface Leading {
    data class Glyph(val res: Int, val muted: Boolean = false) : Leading
    data class Picture(val drawable: Drawable?, val tinted: Boolean = false) : Leading
    class Content(val content: @Composable () -> Unit) : Leading
}

/** [selected] shades the row, for long-press multi-select. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ListRow(
    leading: Leading?,
    title: String,
    supporting: String? = null,
    titleSize: Int = 16,
    trailing: (@Composable () -> Unit)? = null,
    supportingIcon: Int? = null,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .then(if (selected) Modifier.background(colors.secondaryContainer) else Modifier)
            .then(
                when {
                    !enabled -> Modifier.alpha(0.38f)
                    onLongClick != null -> Modifier.combinedClickable(onLongClick = onLongClick, onClick = onClick ?: {})
                    onClick != null -> Modifier.clickable(onClick = onClick)
                    else -> Modifier
                },
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (leading) {
            is Leading.Glyph -> GlyphBadge(leading.res, leading.muted)
            is Leading.Picture -> if (leading.tinted) {
                Badge {
                    DrawableImage(leading.drawable, Modifier.size(24.dp), tint = colors.onTertiaryContainer)
                }
            } else {
                DrawableImage(leading.drawable, Modifier.size(40.dp))
            }
            is Leading.Content -> leading.content()
            null -> {}
        }
        Column(Modifier.weight(1f).padding(start = if (leading == null) 0.dp else 16.dp, end = 8.dp)) {
            Text(title, color = colors.onSurface, fontSize = titleSize.sp)
            if (supporting != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (supportingIcon != null) {
                        Icon(painterResource(supportingIcon), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(supporting, color = colors.onSurfaceVariant, fontSize = 14.sp)
                }
            }
        }
        trailing?.invoke()
    }
}

/** Fits inside, or with [crop] fills and centres. */
@Composable
fun DrawableImage(
    drawable: Drawable?,
    modifier: Modifier = Modifier,
    crop: Boolean = false,
    tint: Color? = null,
) {
    val tintArgb = tint?.toArgb()
    Canvas(modifier) {
        val d = drawable ?: return@Canvas
        val dw = d.intrinsicWidth.takeIf { it > 0 }?.toFloat() ?: size.width
        val dh = d.intrinsicHeight.takeIf { it > 0 }?.toFloat() ?: size.height
        val scale = if (crop) max(size.width / dw, size.height / dh) else min(size.width / dw, size.height / dh)
        val w = dw * scale
        val h = dh * scale
        val left = ((size.width - w) / 2).roundToInt()
        val top = ((size.height - h) / 2).roundToInt()
        drawIntoCanvas { canvas ->
            val bounds = d.copyBounds()
            d.setBounds(left, top, left + w.roundToInt(), top + h.roundToInt())
            if (tintArgb != null) d.setTint(tintArgb)
            canvas.nativeCanvas.save()
            canvas.nativeCanvas.clipRect(0f, 0f, size.width, size.height)
            d.draw(canvas.nativeCanvas)
            canvas.nativeCanvas.restore()
            d.bounds = bounds
        }
    }
}

/** A [ListRow]'s leading glyph. */
@Composable
fun GlyphBadge(res: Int, muted: Boolean = false) {
    Badge(muted) { Icon(painterResource(res), null, Modifier.size(24.dp)) }
}

/** [muted] greys it, for something switched off. */
@Composable
private fun Badge(muted: Boolean = false, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(if (muted) colors.surfaceContainerHighest else colors.tertiaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides
                if (muted) colors.onSurfaceVariant.copy(alpha = 0.6f) else colors.onTertiaryContainer,
            content = content,
        )
    }
}

@Composable
fun Chevron() {
    Icon(
        painterResource(R.drawable.ic_sl_chevron),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The row takes the tap. */
@Composable
fun RowSwitch(checked: Boolean) {
    Switch(
        checked = checked,
        onCheckedChange = null,
        colors = SwitchDefaults.colors(
            checkedThumbColor = MaterialTheme.colorScheme.onTertiary,
            checkedTrackColor = MaterialTheme.colorScheme.tertiary,
        ),
    )
}

@Composable
fun FilledButton(label: String, icon: Int? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier, contentPadding = PaddingValues(horizontal = 24.dp)) {
        if (icon != null) {
            Icon(painterResource(icon), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label)
    }
}

@Composable
fun PlainButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(label) }
}

@Composable
fun ChoiceDialog(
    title: String,
    options: List<String>,
    selected: Int,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                options.forEachIndexed { index, option ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .selectable(index == selected) { onPick(index) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = index == selected, onClick = null)
                        Spacer(Modifier.width(16.dp))
                        Text(option)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
