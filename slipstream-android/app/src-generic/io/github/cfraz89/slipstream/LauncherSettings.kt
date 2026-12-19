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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.HomePart
import io.github.cfraz89.slipstream.launcher.Prefs
import io.github.cfraz89.slipstream.launcher.SplitLayout
import io.github.cfraz89.slipstream.launcher.Wallpapers
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Composable
fun LauncherCard(context: Context, onChange: () -> Unit) {
    Variant.homeAppToLayout(context)
    SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
        SplitRow(context)
        WallpaperRow(context, onChange)
    }
}

@Composable
fun WidgetsCard(context: Context, onChange: () -> Unit) {
    SectionCard(MaterialTheme.colorScheme.surfaceContainer) {
        for (part in HomePart.entries) {
            val shown = part.shown(context)
            val icon = when (part) {
                HomePart.CLOCK -> R.drawable.ic_sl_clock
                HomePart.WEATHER -> io.github.cfraz89.slipstream.launcher.R.drawable.ic_weather_partly
                HomePart.MEDIA -> R.drawable.ic_sl_music
            }
            ListItem(
                checked = shown,
                onCheckedChange = {
                    part.setShown(context, it)
                    onChange()
                },
                leadingContent = { GlyphBadge(icon) },
                trailingContent = { RowSwitch(shown) },
                colors = ListItemDefaults.onCard(),
            ) { Text(part.title) }
        }
    }
}

@Composable
private fun SplitRow(context: Context) {
    val layout = Prefs.splitLayout(context)
    ListItem(
        onClick = { context.startActivity(Profiles.editing(context, Intent(context, SplitActivity::class.java))) },
        leadingContent = { GlyphBadge(R.drawable.ic_sl_columns) },
        supportingContent = { Text(layout.title) },
        trailingContent = { Chevron() },
        colors = ListItemDefaults.onCard(),
    ) { Text("Split") }
}

/** [layout] on a landscape screen, its first side in the accent colour. */
@Composable
fun SplitSketch(layout: SplitLayout, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Sketch(layout.title.substringAfter(' '), chosen, layout.stacked == null && layout.sides > 1, modifier, onClick) { screen, _ ->
        HomeBars.split(screen, listOf(null, null), 0, layout).forEachIndexed { i, side ->
            fill(side.rect, if (i == 0) colors.primary else colors.secondary.copy(alpha = 0.5f))
        }
    }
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

/** Width over height, like most head units. */
private const val SKETCH_ASPECT = 1.8f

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
