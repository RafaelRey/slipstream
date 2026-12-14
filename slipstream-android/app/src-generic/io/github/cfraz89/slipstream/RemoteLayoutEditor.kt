package io.github.cfraz89.slipstream

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import io.github.cfraz89.slipstream.RemoteLayout.Direction
import kotlin.math.abs
import kotlin.math.roundToInt

/** Drag a new control onto the grid; tap one to set it up; long-press and drag to move it. */
@Composable
fun RemoteLayoutScreen(context: Context, onClose: () -> Unit) {
    var layout by remember { mutableStateOf(RemoteLayout.load(context)) }
    var editing by remember { mutableStateOf<Long?>(null) }
    // The grid's top-left in the dialog and its cell, for drops.
    var gridAt by remember { mutableStateOf(Offset.Zero) }
    var cellPx by remember { mutableStateOf(1f) }
    var space by remember { mutableStateOf(RemoteLayout.BASE_COLUMNS) }
    // A new control under the finger, centred on it.
    var adding by remember { mutableStateOf<RemoteLayout.Piece?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    fun write(next: RemoteLayout) {
        layout = next
        RemoteLayout.save(context, next)
    }
    fun add(piece: RemoteLayout.Piece) {
        write(layout.with(piece))
        editing = piece.id
    }
    fun dropped(piece: RemoteLayout.Piece) = piece.at(
        ((finger.x - gridAt.x) / cellPx - piece.width / 2f).roundToInt(),
        ((finger.y - gridAt.y) / cellPx - piece.height / 2f).roundToInt(),
    )
    val colors = MaterialTheme.colorScheme
    val colours = RemoteColours(colors.surfaceContainerHighest, colors.onSurface, colors.primaryContainer, colors.onPrimaryContainer)

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize()) {
            Page {
                TopBar("Remote layout", onClose)
                HeadingNote("Drag a control onto the grid. Tap one to set it up, long-press to move it.")
                Spacer(Modifier.height(12.dp))
                LayoutCanvas(
                    layout, ::write, { editing = it }, adding?.let(::dropped),
                    Modifier.onGloballyPositioned { gridAt = it.positionInRoot() },
                ) { px, columns ->
                    cellPx = px
                    space = columns
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val pad = remember(layout) { RemoteLayout.Pad(RemoteLayout.newId(), 0, 0) }
                    val spare = layout.freeButton()
                    val button = remember(layout) {
                        RemoteLayout.Button(RemoteLayout.newId(), 0, 0, RemoteLayout.Binding.of(spare ?: 0))
                    }
                    for (piece in listOf(pad, button)) {
                        val free = if (piece is RemoteLayout.Button && spare == null) null else layout.placed(piece)
                        var at by remember { mutableStateOf(Offset.Zero) }
                        Column(
                            Modifier
                                .alpha(if (free == null) 0.38f else 1f)
                                .onGloballyPositioned { at = it.positionInRoot() }
                                .pointerInput(piece, free) {
                                    if (free == null) return@pointerInput
                                    detectTapGestures { add(free) }
                                }
                                .pointerInput(piece, free) {
                                    if (free == null) return@pointerInput
                                    detectDragGestures(
                                        onDragStart = {
                                            finger = at + it
                                            adding = piece
                                        },
                                        onDragEnd = {
                                            dropped(piece).takeIf { layout.fits(it) && it.column + it.width <= space }?.let(::add)
                                            adding = null
                                        },
                                        onDragCancel = { adding = null },
                                    ) { change, amount ->
                                        change.consume()
                                        finger += amount
                                    }
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(Modifier.size(PALETTE), contentAlignment = Alignment.Center) {
                                RemotePiece(piece, PALETTE / maxOf(piece.width, piece.height), colours, null, Modifier.size(PALETTE))
                            }
                            Text(
                                if (piece is RemoteLayout.Pad) "D-pad" else "Button",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
            adding?.let { piece ->
                val density = LocalDensity.current
                val cell = with(density) { cellPx.toDp() }
                RemotePiece(
                    piece, cell, colours, null,
                    Modifier
                        .offset {
                            IntOffset(
                                (finger.x - cellPx * piece.width / 2).roundToInt(),
                                (finger.y - cellPx * piece.height / 2).roundToInt(),
                            )
                        }
                        .size(cell * piece.width, cell * piece.height)
                        .alpha(0.85f),
                )
            }
        }
    }
    editing?.let { id ->
        val piece = layout.pieces.firstOrNull { it.id == id }
        if (piece == null) {
            editing = null
        } else {
            PieceDialog(
                piece, layout,
                onChange = { if (layout.fits(it)) write(layout.with(it)) },
                onDelete = {
                    write(layout.without(id))
                    editing = null
                },
                onDone = { editing = null },
            )
        }
    }
}

@Composable
private fun LayoutCanvas(
    layout: RemoteLayout,
    write: (RemoteLayout) -> Unit,
    edit: (Long) -> Unit,
    incoming: RemoteLayout.Piece?,
    modifier: Modifier,
    measured: (cellPx: Float, space: Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val colours = RemoteColours(colors.surfaceContainerHighest, colors.onSurface, colors.primaryContainer, colors.onPrimaryContainer)
    var dragging by remember { mutableStateOf<Long?>(null) }
    var moved by remember { mutableStateOf(Offset.Zero) }
    var resizing by remember { mutableStateOf<Long?>(null) }
    var stretched by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Room for a column beyond those used; fixed through a gesture, as the layout only changes on drops.
        val space = (maxOf(layout.columns, RemoteLayout.BASE_COLUMNS - 1) + 1).coerceAtMost(RemoteLayout.MAX_COLUMNS)
        val cell = maxWidth / space
        val cellPx = with(LocalDensity.current) { cell.toPx() }
        SideEffect { measured(cellPx, space) }
        fun fits(piece: RemoteLayout.Piece) = layout.fits(piece) && piece.column + piece.width <= space
        fun target(piece: RemoteLayout.Piece) =
            piece.at(piece.column + (moved.x / cellPx).roundToInt(), piece.row + (moved.y / cellPx).roundToInt())
        // Where a move or resize would land, and whether it can.
        val landing = layout.pieces.firstOrNull { it.id == dragging }?.let(::target)?.let { it to fits(it) }
            ?: resizing?.let { id ->
                layout.pieces.firstOrNull { it.id == id }?.let { piece ->
                    val to = stretch(piece, stretched, cellPx)
                    (to ?: piece) to (to != null && fits(to))
                }
            }
            ?: incoming?.let { it to fits(it) }
        // The cells in use, and any a landing would add.
        val grown = landing?.takeIf { it.second }?.first
        val columns = maxOf(layout.columns, grown?.let { it.column + it.width } ?: 0)
        val rows = maxOf(layout.rows, grown?.let { it.row + it.height } ?: 0)
        val roomRows = (rows + 1).coerceIn(MIN_ROWS, RemoteLayout.MAX_ROWS)

        Box(
            Modifier.size(maxWidth, cell * roomRows).clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainer),
        ) {
            for (r in 0 until rows) for (c in 0 until columns) {
                Box(
                    Modifier.offset(cell * c, cell * r).size(cell).padding(FRAME_INSET)
                        .border(1.dp, colors.outlineVariant, RoundedCornerShape(FRAME_RADIUS)),
                )
            }
            landing?.let { (to, ok) ->
                Box(
                    Modifier.zIndex(3f).offset(cell * to.column, cell * to.row).size(cell * to.width, cell * to.height).padding(2.dp)
                        .border(2.dp, if (ok) colors.primary else colors.error, RoundedCornerShape(14.dp)),
                )
            }
            for (piece in layout.pieces) {
                if (piece.id == dragging) continue
                Box(
                    Modifier
                        .zIndex(2f)
                        .offset(cell * (piece.column + piece.width) - HANDLE, cell * (piece.row + piece.height) - HANDLE)
                        .size(HANDLE)
                        .pointerInput(piece.id, layout) {
                            detectDragGestures(
                                onDragStart = {
                                    resizing = piece.id
                                    stretched = Offset.Zero
                                },
                                onDragEnd = {
                                    stretch(piece, stretched, cellPx)?.takeIf(::fits)?.let { write(layout.with(it)) }
                                    resizing = null
                                },
                                onDragCancel = { resizing = null },
                            ) { change, amount ->
                                change.consume()
                                stretched += amount
                            }
                        },
                    contentAlignment = Alignment.BottomEnd,
                ) {
                    Box(Modifier.padding(FRAME_INSET).size(HANDLE_GRIP).clip(GRIP).background(colors.primary))
                }
            }
            for (piece in layout.pieces) {
                val drag = piece.id == dragging
                RemotePiece(
                    piece, cell, colours, null,
                    Modifier
                        .zIndex(if (drag) 1f else 0f)
                        .offset(cell * piece.column, cell * piece.row)
                        .then(if (drag) Modifier.offset { IntOffset(moved.x.roundToInt(), moved.y.roundToInt()) } else Modifier)
                        .size(cell * piece.width, cell * piece.height)
                        .pointerInput(piece.id) { detectTapGestures { edit(piece.id) } }
                        .pointerInput(piece.id, layout) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    dragging = piece.id
                                    moved = Offset.Zero
                                },
                                onDragEnd = {
                                    val to = target(piece)
                                    if (fits(to)) write(layout.with(to))
                                    dragging = null
                                    moved = Offset.Zero
                                },
                                onDragCancel = {
                                    dragging = null
                                    moved = Offset.Zero
                                },
                            ) { change, amount ->
                                change.consume()
                                moved += amount
                            }
                        },
                )
            }
        }
    }
}

/** [piece] with its bottom-right corner dragged by [by]; null where it can't take that size. */
private fun stretch(piece: RemoteLayout.Piece, by: Offset, cellPx: Float): RemoteLayout.Piece? {
    var width = piece.width + (by.x / cellPx).roundToInt()
    var height = piece.height + (by.y / cellPx).roundToInt()
    if (piece is RemoteLayout.Pad) {
        // Square: whichever way moved further.
        val side = if (abs(width - piece.width) >= abs(height - piece.height)) width else height
        width = side
        height = side
    }
    return piece.resized(piece.column, piece.row, width, height)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PieceDialog(
    piece: RemoteLayout.Piece,
    layout: RemoteLayout,
    onChange: (RemoteLayout.Piece) -> Unit,
    onDelete: () -> Unit,
    onDone: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val colours = RemoteColours(colors.surfaceContainerHighest, colors.onSurface, colors.primaryContainer, colors.onPrimaryContainer)
    // Which d-pad direction's binding is being set, in Buttons mode.
    var direction by remember { mutableStateOf(Direction.UP) }
    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Page {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { TopBar(if (piece is RemoteLayout.Pad) "D-pad" else "Button", onDone) }
                IconButton(onClick = onDelete) {
                    Icon(painterResource(R.drawable.ic_sl_delete), "Delete", tint = colors.error)
                }
            }
            Box(
                Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(28.dp))
                    .background(colors.surfaceContainer).padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                val cell = PREVIEW / maxOf(piece.width, piece.height)
                RemotePiece(piece, cell, colours, null, Modifier.size(cell * piece.width, cell * piece.height))
            }
            when (piece) {
                is RemoteLayout.Pad -> {
                    Section("Sends") {
                        val buttons = layout.buttonMode(piece)
                        Segmented(
                            "Mode", RemoteLayout.Mode.entries, piece.mode, { it.title },
                            enabled = { it == RemoteLayout.Mode.DPAD || buttons != null },
                        ) {
                            when (it) {
                                RemoteLayout.Mode.DPAD -> onChange(piece.copy(mode = it))
                                RemoteLayout.Mode.BUTTONS -> buttons?.let(onChange)
                            }
                        }
                    }
                    if (piece.mode == RemoteLayout.Mode.BUTTONS) {
                        Section("Directions") {
                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                CLOCKWISE.forEachIndexed { i, d ->
                                    SegmentedButton(
                                        selected = d == direction,
                                        onClick = { direction = d },
                                        shape = SegmentedButtonDefaults.itemShape(i, CLOCKWISE.size),
                                        icon = {},
                                        label = { DirectionGlyph(d) },
                                    )
                                }
                            }
                            val taken = layout.used(piece.id) +
                                Direction.entries.filter { it != direction }.map { piece.binding(it).button }
                            BindingOptions(piece.binding(direction), taken) {
                                onChange(piece.copy(bindings = piece.bindings + (direction to it)))
                            }
                        }
                    }
                }
                is RemoteLayout.Button -> {
                    Section("Sends") {
                        BindingOptions(piece.binding, layout.used(piece.id)) { onChange(piece.copy(binding = it)) }
                    }
                    Section("Look") {
                        Segmented("Shape", RemoteLayout.Shape.entries, piece.shape, { it.title }) { onChange(piece.copy(shape = it)) }
                        Swatches(piece.colour, colours) { onChange(piece.copy(colour = it)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Heading(title)
    SectionCard(
        MaterialTheme.colorScheme.surfaceContainer,
        padding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
    }
}

@Composable
private fun DirectionGlyph(d: Direction) {
    if (d == Direction.CENTER) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(LocalContentColor.current))
    } else {
        val rotation = when (d) {
            Direction.UP -> -90f
            Direction.DOWN -> 90f
            Direction.LEFT -> 180f
            else -> 0f
        }
        Icon(painterResource(R.drawable.ic_sl_chevron), d.title, Modifier.size(18.dp).rotate(rotation))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Swatches(selected: RemoteLayout.Colour, colours: RemoteColours, pick: (RemoteLayout.Colour) -> Unit) {
    val colors = MaterialTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (colour in RemoteLayout.Colour.entries) {
            val chosen = colour == selected
            Box(
                Modifier.size(SWATCH).clip(CircleShape).background(colours.fill(colour))
                    .border(if (chosen) 3.dp else 1.dp, if (chosen) colors.primary else colors.outlineVariant, CircleShape)
                    .semantics { contentDescription = colour.title }
                    .pointerInput(colour) { detectTapGestures { pick(colour) } },
                contentAlignment = Alignment.Center,
            ) {
                if (chosen) {
                    Icon(painterResource(R.drawable.ic_sl_check), null, Modifier.size(20.dp), tint = colours.on(colour))
                }
            }
        }
    }
}

/** A controller button, none of [taken], and what it shows: a label or an icon. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BindingOptions(binding: RemoteLayout.Binding, taken: Set<Int>, onChange: (RemoteLayout.Binding) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val iconed = binding.icon.isNotEmpty()
    var choosing by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Controller button", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        FilledTonalButton(onClick = { choosing = true }) { Text("${binding.button + 1}") }
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Controller button") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (row in (0 until RemoteLayout.BUTTONS).chunked(4)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (button in row) {
                                val chosen = button == binding.button
                                val free = button !in taken
                                Box(
                                    Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(16.dp))
                                        .background(
                                            when {
                                                chosen -> colors.primary
                                                free -> colors.surfaceContainerHighest
                                                else -> Color.Transparent
                                            },
                                        )
                                        .then(
                                            if (free) {
                                                Modifier.clickable {
                                                    val numbered = binding.label == "${binding.button + 1}"
                                                    onChange(binding.copy(button = button, label = if (numbered) "${button + 1}" else binding.label))
                                                    choosing = false
                                                }
                                            } else {
                                                Modifier.border(1.dp, colors.outlineVariant, RoundedCornerShape(16.dp))
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "${button + 1}",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = when {
                                            chosen -> colors.onPrimary
                                            free -> colors.onSurface
                                            else -> colors.onSurface.copy(alpha = 0.38f)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("Cancel") } },
        )
    }
    Segmented("Label", listOf(false, true), iconed, { if (it) "Icon" else "Text" }) { icon ->
        if (icon != iconed) {
            onChange(if (icon) binding.copy(icon = RemoteIcons.names.first()) else binding.copy(icon = "", label = binding.shown()))
        }
    }
    if (iconed) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (name in RemoteIcons.names) {
                val chosen = name == binding.icon
                Box(
                    Modifier.size(ICON_CHOICE).clip(RoundedCornerShape(12.dp))
                        .background(if (chosen) colors.primaryContainer else colors.surfaceContainerHighest)
                        .pointerInput(name) { detectTapGestures { onChange(binding.copy(icon = name)) } },
                    contentAlignment = Alignment.Center,
                ) {
                    RemoteIcons.get(name)?.let {
                        Icon(
                            rememberVectorPainter(it), name,
                            tint = if (chosen) colors.onPrimaryContainer else colors.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    } else {
        OutlinedTextField(
            binding.label, { onChange(binding.copy(label = it)) },
            placeholder = { Text("${binding.button + 1}") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** [title] beside a segmented choice of [options]. */
@Composable
private fun <T> Segmented(
    title: String,
    options: List<T>,
    selected: T,
    name: (T) -> String,
    enabled: (T) -> Boolean = { true },
    pick: (T) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        SingleChoiceSegmentedButtonRow {
            options.forEachIndexed { i, option ->
                SegmentedButton(
                    selected = option == selected,
                    onClick = { pick(option) },
                    enabled = option == selected || enabled(option),
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                    icon = {},
                    label = { Text(name(option)) },
                )
            }
        }
    }
}

private const val MIN_ROWS = 5
private val CLOCKWISE = listOf(Direction.UP, Direction.RIGHT, Direction.DOWN, Direction.LEFT, Direction.CENTER)
private val SWATCH: Dp = 40.dp
private val ICON_CHOICE = 44.dp
/** Touch area at each corner, and the dot drawn in it. */
private val HANDLE = 32.dp
private val PALETTE = 56.dp
private val PREVIEW = 120.dp
private val HANDLE_GRIP = 22.dp
private val FRAME_INSET = 4.dp
private val FRAME_RADIUS = 12.dp

/** Bottom-right triangle, its corner rounded like a cell frame's. */
private val GRIP = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val triangle = Path().apply {
            moveTo(size.width, 0f)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        val radius = with(density) { FRAME_RADIUS.toPx() }
        val frame = Path().apply {
            addRoundRect(
                RoundRect(
                    -size.width, -size.height, size.width, size.height,
                    bottomRightCornerRadius = CornerRadius(radius),
                ),
            )
        }
        return Outline.Generic(Path.combine(PathOperation.Intersect, triangle, frame))
    }
}
