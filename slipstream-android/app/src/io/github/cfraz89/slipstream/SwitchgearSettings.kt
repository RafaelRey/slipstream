package io.github.cfraz89.slipstream

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.cfraz89.slipstream.ui.R as UiR

/** [new] until first saved. */
private class Editing(val mapping: Mapping, val new: Boolean)

@Composable
fun SwitchgearRow(context: Context, device: KnownDevice) {
    var revision by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf(false) }
    // Read so changes recompose the row.
    @Suppress("UNUSED_EXPRESSION") revision
    val automatic = Mappings.chosen(context, device.address) == null
    val mapping = Mappings.of(context, device.address).name
    ListItem(
        onClick = { open = true },
        leadingContent = { GlyphBadge(R.drawable.ic_sl_dpad) },
        supportingContent = { Text(if (automatic) "Automatic · $mapping" else mapping) },
        trailingContent = { Chevron() },
        shapes = ListItemDefaults.segmentShapes(),
        colors = ListItemDefaults.segmentColors(),
    ) { Text("Switchgear") }
    if (open) {
        SwitchgearScreen(context, device) {
            open = false
            revision++
        }
    }
}

@Composable
private fun SwitchgearScreen(context: Context, device: KnownDevice, onClose: () -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<Editing?>(null) }
    @Suppress("UNUSED_EXPRESSION") revision
    val address = device.address
    val chosen = Mappings.chosen(context, address)
    val pad = Mappings.padFor(context, address)
    fun choose(id: String?) {
        Mappings.choose(context, address, id)
        revision++
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Page({ TopBar("Switchgear", onClose, subtitle = device.title) }) {
            val ownMappings = Mappings.forDevice(context, address)
            if (ownMappings.isNotEmpty()) {
                Heading("For ${device.title}")
                SegmentedList {
                    for (mapping in ownMappings) {
                        MappingRow(mapping, pad, chosen == mapping.id) { choose(mapping.id) }
                    }
                }
            }

            Heading("All mappings")
            TextField(
                query, { query = it },
                placeholder = { Text("Search mappings") },
                leadingIcon = { Icon(painterResource(UiR.drawable.ic_sl_search), null) },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
            )
            val automatic = Mappings.automatic(context, address)
            val auto = automatic.copy(id = "", name = "Automatic", description = "Picks the mapping for the device. Now: ${automatic.name}")
            val matches = (listOf(auto) + Mappings.all(context)).filter {
                query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) ||
                    it.description.contains(query.trim(), ignoreCase = true)
            }
            SegmentedList {
                if (matches.isEmpty()) {
                    ListItem(
                        leadingContent = { GlyphBadge(UiR.drawable.ic_sl_info) },
                        shapes = ListItemDefaults.segmentShapes(),
                        colors = ListItemDefaults.segmentColors(),
                    ) { Text("No mappings match") }
                }
                for (mapping in matches) {
                    if (mapping === auto) {
                        MappingRow(auto, pad, chosen == null, glyph = UiR.drawable.ic_sl_device) { choose(null) }
                        continue
                    }
                    MappingRow(
                        mapping, pad, chosen == mapping.id,
                        onEdit = if (mapping.builtIn) null else ({ editing = Editing(mapping, new = false) }),
                    ) { choose(mapping.id) }
                }
            }
            Row(Modifier.padding(top = 16.dp)) {
                FilledButton("New custom mapping") {
                    editing = Editing(Mappings.copyOf(Mappings.of(context, address)), new = true)
                }
            }
        }

        editing?.let { e ->
            MappingEditor(
                e, pad,
                onSave = {
                    Mappings.save(context, it)
                    if (e.new) Mappings.choose(context, address, it.id)
                    editing = null
                    revision++
                },
                onDelete = {
                    Mappings.delete(context, e.mapping.id)
                    editing = null
                    revision++
                },
                onClose = { editing = null },
            )
        }
    }
}

@Composable
private fun MappingRow(
    mapping: Mapping,
    pad: Pad,
    selected: Boolean,
    glyph: Int? = null,
    onEdit: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    var showing by remember { mutableStateOf(false) }
    ListItem(
        selected = selected,
        onClick = onClick,
        leadingContent = {
            GlyphBadge(glyph ?: if (Action.NEXT in mapping.actions.values) R.drawable.ic_sl_dial else R.drawable.ic_sl_dpad)
        },
        supportingContent = mapping.description.ifEmpty { null }?.let { { Text(it) } },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onEdit != null) PlainButton("Edit", onEdit)
                IconButton(onClick = { showing = true }) {
                    Icon(painterResource(UiR.drawable.ic_sl_info), "What each button does")
                }
                if (selected) Icon(painterResource(UiR.drawable.ic_sl_check), "Chosen", tint = MaterialTheme.colorScheme.primary)
            }
        },
        shapes = ListItemDefaults.segmentShapes(choice = true),
        colors = ListItemDefaults.segmentColors(choice = true),
    ) { Text(mapping.name) }
    if (showing) MappingDiagram(mapping, pad) { showing = false }
}

@Composable
private fun MappingDiagram(mapping: Mapping, pad: Pad, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(mapping.name) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                PadDrawing(mapping, pad)
                if (pad.buttons.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        for (input in pad.buttons) SideButton(mapping, input)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

private val PAD_RING = 72.dp
private val PAD_CENTRE = 34.dp
private val PAD_LABEL = 68.dp
private val LINE = 2.5.dp

@Composable
private fun PadDrawing(
    mapping: Mapping,
    pad: Pad,
    onInputClick: ((Input, String) -> Unit)? = null,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        PadRing(mapping, pad, onInputClick)
        // The centre circle only has room for the action.
        if (listOf(mapping.doublePress, mapping.longPress).any { (it[pad.centre] ?: Action.NONE) != Action.NONE }) {
            Text(
                "Centre",
                Modifier.padding(top = 12.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            GestureLabels(mapping, pad.centre)
        }
    }
}

@Composable
private fun PadRing(mapping: Mapping, pad: Pad, onInputClick: ((Input, String) -> Unit)?) {
    val line = MaterialTheme.colorScheme.onSurface
    Box(Modifier.size(PAD_RING * 2 + PAD_LABEL * 2 + 8.dp, PAD_RING * 2 + 112.dp)) {
        Canvas(Modifier.align(Alignment.Center).size(PAD_RING * 2)) {
            val stroke = Stroke(LINE.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val ring = PAD_RING.toPx() - stroke.width / 2
            val middle = PAD_CENTRE.toPx()
            drawCircle(line, ring, center, style = stroke)
            drawCircle(line, middle, center, style = stroke)
            // Up chevron, rotated for each arrow.
            val at = center.y - (ring + middle) / 2
            val half = 7.dp.toPx()
            val chevron = Path().apply {
                moveTo(center.x - half, at + half / 2)
                lineTo(center.x, at - half / 2)
                lineTo(center.x + half, at + half / 2)
            }
            for (turn in listOf(0f, 90f, 180f, 270f)) {
                rotate(turn, center) { drawPath(chevron, line, style = stroke) }
            }
        }
        PadLabel(mapping, pad.up, Modifier.align(Alignment.TopCenter).width(PAD_RING * 2))
        PadLabel(mapping, pad.down, Modifier.align(Alignment.BottomCenter).width(PAD_RING * 2))
        PadLabel(mapping, pad.left, Modifier.align(Alignment.CenterStart).width(PAD_LABEL))
        PadLabel(mapping, pad.right, Modifier.align(Alignment.CenterEnd).width(PAD_LABEL))
        ActionLabel(mapping, pad.centre, Modifier.align(Alignment.Center).width(PAD_CENTRE * 2 - 8.dp))
        if (onInputClick != null) {
            val offset = (PAD_RING + PAD_CENTRE) / 2
            PadInputTarget(pad.up, "Up", Modifier.align(Alignment.Center).offset(y = -offset), onInputClick)
            PadInputTarget(pad.down, "Down", Modifier.align(Alignment.Center).offset(y = offset), onInputClick)
            PadInputTarget(pad.left, "Left", Modifier.align(Alignment.Center).offset(x = -offset), onInputClick)
            PadInputTarget(pad.right, "Right", Modifier.align(Alignment.Center).offset(x = offset), onInputClick)
            PadInputTarget(pad.centre, "Centre", Modifier.align(Alignment.Center), onInputClick)
        }
    }
}

@Composable
private fun SideButton(mapping: Mapping, input: Input, onInputClick: ((Input, String) -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val modifier = Modifier.width(PAD_LABEL).then(onInputClick?.let { click ->
        Modifier.clickable(onClickLabel = "Edit ${input.title} button") { click(input, input.title) }
    } ?: Modifier)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(52.dp).border(LINE, colors.onSurface, CircleShape), contentAlignment = Alignment.Center) {
            when (input) {
                Input.BACK -> Icon(painterResource(UiR.drawable.ic_sl_nav_back), null)
                Input.HOME -> Icon(painterResource(UiR.drawable.ic_sl_nav_home), null)
                Input.VOICE -> Icon(painterResource(UiR.drawable.ic_sl_mic), null)
                else -> Text(input.title, style = MaterialTheme.typography.labelSmall)
            }
        }
        Text(input.title, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        PadLabel(mapping, input, Modifier.fillMaxWidth())
    }
}

@Composable
private fun PadLabel(mapping: Mapping, input: Input, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        ActionLabel(mapping, input)
        GestureLabels(mapping, input)
    }
}

@Composable
private fun ActionLabel(mapping: Mapping, input: Input, modifier: Modifier = Modifier) {
    Text(
        mapping.action(input).title,
        modifier,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
        maxLines = 2,
    )
}

@Composable
private fun GestureLabels(mapping: Mapping, input: Input) {
    val labels = listOfNotNull(
        mapping.doublePress[input]?.takeIf { it != Action.NONE }?.let { "2× ${it.title}" },
        mapping.longPress[input]?.takeIf { it != Action.NONE }?.let { "Hold: ${it.title}" },
    )
    for (label in labels) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

@Composable
private fun PadInputTarget(input: Input, title: String, modifier: Modifier, onInputClick: (Input, String) -> Unit) {
    Box(modifier.size(48.dp).clickable(onClickLabel = "Edit $title button") { onInputClick(input, title) })
}

private enum class Press(val title: String) { SINGLE("Single press"), DOUBLE("Double press"), LONG("Long press") }

@Composable
private fun MappingEditor(editing: Editing, pad: Pad, onSave: (Mapping) -> Unit, onDelete: () -> Unit, onClose: () -> Unit) {
    val mapping = editing.mapping
    var name by remember { mutableStateOf(mapping.name) }
    var actions by remember {
        mutableStateOf(mapOf(Press.SINGLE to mapping.actions, Press.DOUBLE to mapping.doublePress, Press.LONG to mapping.longPress))
    }
    var selectedInput by remember { mutableStateOf<Pair<Input, String>?>(null) }
    var picking by remember { mutableStateOf<Press?>(null) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Page({ TopBar(if (editing.new) "New mapping" else "Edit mapping", onClose) }) {
            OutlinedTextField(
                name, { name = it },
                label = { Text("Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
            val preview = mapping.copy(
                actions = actions.getValue(Press.SINGLE),
                doublePress = actions.getValue(Press.DOUBLE),
                longPress = actions.getValue(Press.LONG),
                pad = pad,
            )
            if (selectedInput == null) {
                Heading("Physical controls", Modifier.padding(top = 24.dp, bottom = 2.dp))
                HeadingNote("Tap a button to set its actions")
                SectionCard(MaterialTheme.colorScheme.surfaceContainer, padding = PaddingValues(vertical = 16.dp)) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        PadDrawing(preview, pad) { input, title -> selectedInput = input to title }
                        if (pad.buttons.isNotEmpty()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                                for (input in pad.buttons) {
                                    SideButton(preview, input) { _, title -> selectedInput = input to title }
                                }
                            }
                        }
                    }
                }
            } else {
                val (input, title) = selectedInput!!
                Heading("$title button", Modifier.padding(top = 24.dp, bottom = 2.dp))
                HeadingNote("Input received: ${input.title}", Modifier)
                Heading("Action on screen")
                SegmentedList {
                    for (press in Press.entries) {
                        ListItem(
                            onClick = { picking = press },
                            leadingContent = { GlyphBadge(UiR.drawable.ic_sl_remote) },
                            supportingContent = { Text((actions.getValue(press)[input] ?: Action.NONE).title) },
                            trailingContent = { Chevron() },
                            shapes = ListItemDefaults.segmentShapes(),
                            colors = ListItemDefaults.segmentColors(),
                        ) { Text(press.title) }
                    }
                }
                Row(Modifier.padding(start = 16.dp, top = 12.dp)) {
                    PlainButton("Back to controls") {
                        selectedInput = null
                        picking = null
                    }
                }
            }
            Row(Modifier.padding(top = 16.dp)) {
                FilledButton("Save") {
                    // Without double or long actions the input fires on press, undelayed.
                    fun gestures(press: Press) = actions.getValue(press).filterValues { it != Action.NONE }
                    onSave(
                        mapping.copy(
                            name = name.trim().ifEmpty { mapping.name },
                            actions = actions.getValue(Press.SINGLE),
                            doublePress = gestures(Press.DOUBLE),
                            longPress = gestures(Press.LONG),
                            pad = pad,
                        ),
                    )
                }
                if (!editing.new) PlainButton("Delete", onDelete)
            }
        }
        picking?.let { press ->
            val (input, title) = selectedInput ?: return@let
            val options = Action.entries
            val current = actions.getValue(press)
            ChoiceDialog(
                "Action for $title button · ${press.title.lowercase()}",
                options.map { it.title },
                options.indexOf(current[input] ?: Action.NONE),
                { picking = null },
            ) {
                actions = actions + (press to current + (input to options[it]))
                picking = null
            }
        }
    }
}
