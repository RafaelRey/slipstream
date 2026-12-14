package io.github.cfraz89.slipstream

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.RemoteLayout.Direction

/** What the pieces are drawn in. */
class RemoteColours(
    val neutral: Color,
    val onNeutral: Color,
    val accent: Color,
    val onAccent: Color,
)

/** A key's down and up. */
typealias RemotePress = (code: Int, down: Boolean) -> Unit

private val SWATCHES = mapOf(
    RemoteLayout.Colour.RED to Color(0xFFC62828),
    RemoteLayout.Colour.ORANGE to Color(0xFFEF6C00),
    RemoteLayout.Colour.YELLOW to Color(0xFFF9A825),
    RemoteLayout.Colour.GREEN to Color(0xFF2E7D32),
    RemoteLayout.Colour.BLUE to Color(0xFF1565C0),
    RemoteLayout.Colour.PURPLE to Color(0xFF6A1B9A),
)

fun RemoteColours.fill(colour: RemoteLayout.Colour) = when (colour) {
    RemoteLayout.Colour.NEUTRAL -> neutral
    RemoteLayout.Colour.ACCENT -> accent
    else -> SWATCHES.getValue(colour)
}

fun RemoteColours.on(colour: RemoteLayout.Colour) = when (colour) {
    RemoteLayout.Colour.NEUTRAL -> onNeutral
    RemoteLayout.Colour.ACCENT -> onAccent
    else -> if (SWATCHES.getValue(colour).luminance() > 0.5f) Color.Black else Color.White
}

/** [layout]'s pieces on cells of [cell]; [press] null draws them inert. */
@Composable
fun RemoteGrid(layout: RemoteLayout, cell: Dp, colours: RemoteColours, press: RemotePress?, modifier: Modifier = Modifier) {
    Box(modifier.size(cell * layout.columns, cell * layout.rows)) {
        for (piece in layout.pieces) {
            RemotePiece(
                piece, cell, colours, press,
                Modifier.offset(cell * piece.column, cell * piece.row).size(cell * piece.width, cell * piece.height),
            )
        }
    }
}

@Composable
fun RemotePiece(piece: RemoteLayout.Piece, cell: Dp, colours: RemoteColours, press: RemotePress?, modifier: Modifier = Modifier) {
    val gap = cell * GAP
    Box(modifier.padding(gap)) {
        when (piece) {
            is RemoteLayout.Pad -> Pad(piece, colours, press)
            is RemoteLayout.Button -> {
                // Faces and corners keep the size of a default button's on larger ones.
                val scale = cell * minOf(1.5f, piece.width.toFloat(), piece.height.toFloat())
                val shape = if (piece.shape == RemoteLayout.Shape.CIRCLE) CircleShape else RoundedCornerShape(scale * 0.22f)
                Key(
                    piece.binding.code, piece.binding.shown(), shape,
                    colours.fill(piece.colour), colours.on(piece.colour), press,
                    Modifier.matchParentSize(),
                ) { Face(piece.binding, colours.on(piece.colour), scale) }
            }
        }
    }
}

@Composable
private fun BoxScope.Pad(pad: RemoteLayout.Pad, colours: RemoteColours, press: RemotePress?) {
    val buttons = pad.mode == RemoteLayout.Mode.BUTTONS
    fun code(d: Direction) = if (buttons) pad.binding(d).code else d.key
    // What a direction shows in place of its arrow, if anything.
    fun face(d: Direction) = if (buttons) pad.binding(d).takeIf { it.label.isNotBlank() || RemoteIcons.get(it.icon) != null } else null
    fun label(d: Direction) = face(d)?.let { it.label.ifBlank { if (it.icon == d.icon) d.title else it.icon } }
    BoxWithConstraints(Modifier.matchParentSize()) {
        // A third of the pad each way: arms and centre.
        val unit = maxWidth / 3
        val cell = unit * 1.5f
        val round = !buttons
        if (round) Box(Modifier.matchParentSize().clip(CircleShape).background(colours.neutral))
        for (d in listOf(Direction.UP, Direction.DOWN, Direction.LEFT, Direction.RIGHT)) {
            val align = when (d) {
                Direction.UP -> Alignment.TopCenter
                Direction.DOWN -> Alignment.BottomCenter
                Direction.LEFT -> Alignment.CenterStart
                else -> Alignment.CenterEnd
            }
            val rotation = when (d) {
                Direction.UP -> -90f
                Direction.DOWN -> 90f
                Direction.LEFT -> 180f
                else -> 0f
            }
            val shape = if (round) CircleShape else RoundedCornerShape(unit * 0.22f)
            Key(
                code(d), label(d) ?: d.title, shape, colours.neutral, colours.onNeutral, press,
                Modifier.align(align).size(unit).padding(if (round) 0.dp else unit * 0.04f),
            ) {
                val binding = face(d)
                if (binding != null) {
                    Face(binding, colours.onNeutral, cell)
                } else {
                    Icon(
                        painterResource(R.drawable.ic_sl_chevron), null, tint = colours.onNeutral,
                        modifier = Modifier.size(unit * 0.44f).rotate(rotation),
                    )
                }
            }
        }
        Key(
            code(Direction.CENTER), label(Direction.CENTER) ?: "Select",
            if (round) CircleShape else RoundedCornerShape(unit * 0.22f), colours.accent, colours.onAccent, press,
            Modifier.align(Alignment.Center).size(unit).padding(if (round) 0.dp else unit * 0.04f),
        ) { face(Direction.CENTER)?.let { Face(it, colours.onAccent, cell) } }
    }
}

/** Its icon, else its label or number. */
@Composable
private fun Face(binding: RemoteLayout.Binding, colour: Color, cell: Dp) {
    val icon = RemoteIcons.get(binding.icon)
    if (icon != null) {
        Icon(rememberVectorPainter(icon), null, tint = colour, modifier = Modifier.size(cell * 0.4f))
    } else {
        Label(binding.shown(), colour, cell)
    }
}

@Composable
private fun Label(text: String, colour: Color, cell: Dp) {
    Text(
        text,
        style = TextStyle(color = colour, fontWeight = FontWeight.SemiBold, fontSize = with(LocalDensity.current) { (cell * 0.2f).toSp() }),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = cell * 0.06f),
    )
}

/** Held while the finger is down, so long presses work. */
@Composable
private fun Key(
    code: Int,
    description: String,
    shape: Shape,
    fill: Color,
    tint: Color,
    press: RemotePress?,
    modifier: Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val input = if (press == null) Modifier else Modifier
        .semantics {
            role = Role.Button
            contentDescription = description
            onClick {
                press(code, true)
                press(code, false)
                true
            }
        }
        .pointerInput(code) {
            awaitEachGesture {
                awaitFirstDown().consume()
                pressed = true
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                press(code, true)
                // Released even if the gesture is cancelled, or the key repeats on.
                try {
                    waitForUpOrCancellation()
                } finally {
                    pressed = false
                    press(code, false)
                }
            }
        }
    Box(
        modifier.clip(shape).background(fill)
            .background(if (pressed) tint.copy(alpha = 0.16f) else Color.Transparent)
            .then(input),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/** Of a cell, around each piece. */
private const val GAP = 0.075f
