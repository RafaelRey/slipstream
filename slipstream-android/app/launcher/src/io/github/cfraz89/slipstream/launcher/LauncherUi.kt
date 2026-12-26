package io.github.cfraz89.slipstream.launcher

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import io.github.cfraz89.slipstream.focusIndicator
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em

/** Rajdhani, OFL. */
val Hud = FontFamily(
    Font(R.font.hud_light, FontWeight.Light),
    Font(R.font.hud_medium, FontWeight.Medium),
    Font(R.font.hud_semibold, FontWeight.SemiBold),
)

/** From res/values/colors.xml and res/color. */
object Palette {
    val background @Composable get() = colorResource(R.color.background)
    val text @Composable get() = colorResource(R.color.text_primary)
    val textSecondary @Composable get() = colorResource(R.color.text_secondary)
    val accent @Composable get() = colorResource(R.color.accent)
    val onAccent @Composable get() = colorResource(R.color.on_accent)
    val tonal @Composable get() = colorResource(R.color.tonal)
    val onTonal @Composable get() = colorResource(R.color.on_tonal)
    val sheet @Composable get() = colorResource(R.color.sheet)
    val card @Composable get() = colorResource(R.color.slot)
    val divider @Composable get() = colorResource(R.color.divider)
    val ripple @Composable get() = colorResource(R.color.ripple)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LauncherTheme(content: @Composable () -> Unit) {
    MaterialExpressiveTheme(
        colorScheme = darkColorScheme(
            primary = Palette.accent,
            onPrimary = Palette.onAccent,
            secondaryContainer = Palette.tonal,
            onSecondaryContainer = Palette.onTonal,
            background = Palette.background,
            surface = Palette.background,
            onBackground = Palette.text,
            onSurface = Palette.text,
            onSurfaceVariant = Palette.textSecondary,
        ),
        content = content,
    )
}

/** Shadowed to stay legible on light wallpapers. */
@Composable
fun hudText(size: TextUnit, weight: FontWeight = FontWeight.Medium, color: Color = Palette.text) =
    TextStyle(
        fontFamily = Hud,
        fontWeight = weight,
        fontSize = size,
        color = color,
        shadow = Shadow(Color(0x99000000), Offset(0f, 1f), 6f),
    )

@Composable
fun hudCaption(scale: Float = 1f): TextStyle =
    hudText(sp(R.dimen.status_detail_size) * scale, color = Palette.textSecondary)
        .copy(letterSpacing = 0.12.em)

@Composable
fun sp(id: Int): TextUnit = with(LocalDensity.current) { dimensionResource(id).toSp() }

val CardShape @Composable get() = RoundedCornerShape(dimensionResource(R.dimen.corner_radius))

/**
 * Shrinks on press, so feedback shows despite stream lag, and draws an accent ring when focused;
 * the ripple's focus tint is too faint on a wallpaper.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tappable(
    shape: Shape,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.94f else 1f,
        MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "press",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
        .focusIndicator(focused, Palette.accent, shape)
        .clip(shape)
        .combinedClickable(
            interactionSource = interaction,
            indication = ripple(color = Palette.ripple),
            onLongClick = onLongClick,
            onClick = onClick,
        )
}

