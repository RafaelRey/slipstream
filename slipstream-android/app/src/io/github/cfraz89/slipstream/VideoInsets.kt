package io.github.cfraz89.slipstream

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.ui.R
import kotlinx.coroutines.delay

/** Head unit pixels hidden on each side, in place of what the head unit reports. */
data class Insets(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    override fun toString() = "$left, $top, $right, $bottom"
}

/** Per head unit, by address; see [UnitSettings]. */
object VideoInsets {
    const val KEY = "video_insets"
    const val KEY_CUSTOM = "video_insets_custom"
    const val CUSTOM = "custom"

    /** Stored id to name and insets. */
    val PRESETS = linkedMapOf(
        "1000mtx" to ("CFMOTO 1000MT-X" to Insets(0, 224, 0, 0)),
    )

    /** Null when off. */
    fun selected(context: Context, address: String?): String? = UnitSettings.get(context, address, KEY, "").ifEmpty { null }

    /** The connected unit's; null when off. */
    fun current(context: Context, address: String? = UnitSettings.current(context)): Insets? =
        when (val id = selected(context, address)) {
            CUSTOM -> custom(context, address)
            else -> PRESETS[id]?.second
        }

    fun custom(context: Context, address: String?): Insets {
        val parts = UnitSettings.get(context, address, KEY_CUSTOM, "").split(',').map { it.trim().toIntOrNull() ?: 0 }
        return if (parts.size == 4) Insets(parts[0], parts[1], parts[2], parts[3]) else Insets(0, 0, 0, 0)
    }

    fun summary(context: Context, address: String?): String = when (val id = selected(context, address)) {
        CUSTOM -> "Custom"
        else -> PRESETS[id]?.first ?: "Off"
    }

    fun select(context: Context, address: String, id: String?, custom: Insets? = null) {
        UnitSettings.put(context, address, KEY, id)
        if (custom != null) UnitSettings.put(context, address, KEY_CUSTOM, custom.toString())
        if (address.equals(Profiles.activeUnitAddress(), ignoreCase = true)) Session.current?.layoutChanged()
    }
}

@Composable
fun VideoInsetsRow(address: String, onChange: () -> Unit) {
    val context = LocalContext.current
    var choosing by remember { mutableStateOf(false) }
    val ids = listOf<String?>(null) + VideoInsets.PRESETS.keys + VideoInsets.CUSTOM
    val names = listOf("Off") + VideoInsets.PRESETS.values.map { it.first } + "Custom"
    val selected = VideoInsets.selected(context, address)
    ListItem(
        onClick = { choosing = true },
        leadingContent = { GlyphBadge(R.drawable.ic_sl_screen) },
        supportingContent = { Text("In case automatic negotiation fails") },
        trailingContent = { Text(VideoInsets.summary(context, address), style = MaterialTheme.typography.bodyMedium) },
        colors = ListItemDefaults.onCard(),
    ) { Text("Override video insets") }
    if (choosing) {
        ChoiceDialog("Override video insets", names, ids.indexOf(selected), { choosing = false }) {
            choosing = false
            VideoInsets.select(context, address, ids[it])
            onChange()
        }
    }
    if (selected == VideoInsets.CUSTOM) CustomInsets(context, address)
}

private const val SAVE_DELAY_MS = 800L

/**
 * Saves once typing pauses, and on leaving, without [VideoInsetsRow]'s onChange, so the screen
 * doesn't rebuild under the fields.
 */
@Composable
private fun CustomInsets(context: Context, address: String) {
    val initial = remember { VideoInsets.custom(context, address) }
    var left by remember { mutableStateOf(initial.left.toString()) }
    var top by remember { mutableStateOf(initial.top.toString()) }
    var right by remember { mutableStateOf(initial.right.toString()) }
    var bottom by remember { mutableStateOf(initial.bottom.toString()) }
    fun save() {
        val v = listOf(left, top, right, bottom).map { it.toIntOrNull() ?: return }
        val insets = Insets(v[0], v[1], v[2], v[3])
        if (insets != VideoInsets.custom(context, address)) VideoInsets.select(context, address, VideoInsets.CUSTOM, insets)
    }
    LaunchedEffect(left, top, right, bottom) {
        delay(SAVE_DELAY_MS)
        save()
    }
    DisposableEffect(Unit) { onDispose { save() } }
    // A cross, each field on its side.
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Spacer(Modifier.weight(1f))
            InsetField("Top", top, Modifier.weight(1f)) { top = it }
            Spacer(Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InsetField("Left", left, Modifier.weight(1f)) { left = it }
            Spacer(Modifier.weight(1f))
            InsetField("Right", right, Modifier.weight(1f)) { right = it }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Spacer(Modifier.weight(1f))
            InsetField("Bottom", bottom, Modifier.weight(1f)) { bottom = it }
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun InsetField(label: String, value: String, modifier: Modifier, onValue: (String) -> Unit) {
    OutlinedTextField(
        value,
        { onValue(it.filter(Char::isDigit).take(4)) },
        modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}
