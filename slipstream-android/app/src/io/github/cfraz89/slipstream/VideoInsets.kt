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
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.ui.R
import kotlinx.coroutines.delay

/** Head unit pixels hidden on each side, in place of what the head unit reports. */
data class Insets(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    override fun toString() = "$left, $top, $right, $bottom"
}

object VideoInsets {
    private const val KEY = "video_insets"
    private const val KEY_CUSTOM = "video_insets_custom"
    const val CUSTOM = "custom"

    /** Stored id to name and insets. */
    val PRESETS = linkedMapOf(
        "1000mtx" to ("CFMOTO 1000MT-X" to Insets(0, 224, 0, 0)),
    )

    /** Null when off. */
    fun selected(context: Context): String? = Variant.setting(context, KEY, "").ifEmpty { null }

    /** Null when off. */
    fun current(context: Context): Insets? = when (val id = selected(context)) {
        CUSTOM -> custom(context)
        else -> PRESETS[id]?.second
    }

    fun custom(context: Context): Insets {
        val parts = Variant.setting(context, KEY_CUSTOM, "").split(',').map { it.trim().toIntOrNull() ?: 0 }
        return if (parts.size == 4) Insets(parts[0], parts[1], parts[2], parts[3]) else Insets(0, 0, 0, 0)
    }

    fun summary(context: Context): String = when (val id = selected(context)) {
        CUSTOM -> "Custom"
        else -> PRESETS[id]?.first ?: "Off"
    }

    fun select(context: Context, id: String?, custom: Insets? = null) {
        Variant.prefs(context).edit().apply {
            if (id == null) remove(KEY) else putString(KEY, id)
            if (custom != null) putString(KEY_CUSTOM, custom.toString())
        }.apply()
        Session.current?.layoutChanged()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoInsetsRow(onChange: () -> Unit) {
    val context = LocalContext.current
    var choosing by remember { mutableStateOf(false) }
    val ids = listOf<String?>(null) + VideoInsets.PRESETS.keys + VideoInsets.CUSTOM
    val names = listOf("Off") + VideoInsets.PRESETS.values.map { it.first } + "Custom"
    val selected = VideoInsets.selected(context)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlyphBadge(R.drawable.ic_sl_screen)
        Spacer(Modifier.width(16.dp))
        ExposedDropdownMenuBox(choosing, { choosing = it }, Modifier.weight(1f)) {
            OutlinedTextField(
                VideoInsets.summary(context),
                {},
                Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                readOnly = true,
                singleLine = true,
                label = { Text("Override video insets") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(choosing) },
            )
            ExposedDropdownMenu(choosing, { choosing = false }) {
                ids.forEachIndexed { index, id ->
                    DropdownMenuItem(
                        { Text(names[index]) },
                        {
                            choosing = false
                            VideoInsets.select(context, id)
                            onChange()
                        },
                        trailingIcon = if (id == selected) {
                            { Icon(painterResource(R.drawable.ic_sl_check), "Selected") }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
    if (selected == VideoInsets.CUSTOM) CustomInsets(context)
}

private const val SAVE_DELAY_MS = 800L

/**
 * Saves once typing pauses, and on leaving, without [VideoInsetsRow]'s onChange, so the screen
 * doesn't rebuild under the fields.
 */
@Composable
private fun CustomInsets(context: Context) {
    val initial = remember { VideoInsets.custom(context) }
    var left by remember { mutableStateOf(initial.left.toString()) }
    var top by remember { mutableStateOf(initial.top.toString()) }
    var right by remember { mutableStateOf(initial.right.toString()) }
    var bottom by remember { mutableStateOf(initial.bottom.toString()) }
    fun save() {
        val v = listOf(left, top, right, bottom).map { it.toIntOrNull() ?: return }
        val insets = Insets(v[0], v[1], v[2], v[3])
        if (insets != VideoInsets.custom(context)) VideoInsets.select(context, VideoInsets.CUSTOM, insets)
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
