package io.github.cfraz89.slipstream

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.ui.R

// Settings rows shared by both builds. [onChange] makes the screen re-read its settings.

/** Percent. */
private val SCALES = listOf(75, 90, 100, 115, 130, 150, 175)

/** CarPlay hosts, as name and address. */
fun pairedDevices(context: Context): List<Pair<String, String>> {
    val devices = mutableListOf<Pair<String, String>>()
    val adapter = context.getSystemService(BluetoothManager::class.java).adapter
    if (adapter?.isEnabled == true &&
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    ) {
        for (device in adapter.bondedDevices) {
            if (Bluetooth.hostsIap(device.uuids)) devices += (device.name ?: device.address) to device.address
        }
    }
    return devices
}

/** One per line. Not for the default. */
fun headUnitsSummary(context: Context, id: String): String {
    val known = Devices.all(context)
    return Profiles.devicesOf(context, id)
        .joinToString("\n") { d -> known.firstOrNull { it.address.equals(d.address, ignoreCase = true) }?.title ?: d.name }
        .ifEmpty { "No head units" }
}

@Composable
fun OnConnectRow() {
    val context = LocalContext.current
    val app = Choices.current(context)
    val glyph = app == Previews.HOME && Choices.homeApp(context) == null
    ListItem(
        onClick = { context.startActivity(Profiles.editing(context, Intent(context, OnConnectActivity::class.java))) },
        leadingContent = { PictureBadge(Choices.icon(context, app), tinted = glyph) },
        supportingContent = { Text(Choices.name(context, app)) },
        trailingContent = { Chevron() },
        colors = ListItemDefaults.onCard(),
    ) { Text("Home screen") }
}

/** A legacy absolute density shows as Custom. */
@Composable
fun ScaleRow(onChange: () -> Unit) {
    val context = LocalContext.current
    val custom = Variant.setting(context, ScreenStream.KEY_SCALE, "").isEmpty() &&
        Variant.setting(context, ScreenStream.KEY_DENSITY, "").isNotEmpty()
    PercentRow(R.drawable.ic_sl_text_size, "Scale", "Scale on the head unit", ScreenStream.KEY_SCALE, SCALES, if (custom) "Custom" else null) {
        Variant.prefs(context).edit().remove(ScreenStream.KEY_DENSITY).apply()
        onChange()
    }
}

@Composable
fun BarSizeRow() {
    val context = LocalContext.current
    var size by remember { mutableIntStateOf(Navbar.size(context)) }
    LaunchedEffect(size) {
        if (size == Navbar.size(context)) return@LaunchedEffect
        delay(SCALE_SETTLE_MS)
        Variant.prefs(context).edit().putString(Navbar.KEY_SIZE, size.toString()).apply()
        Session.current?.navbarChanged()
    }
    ListItem(
        leadingContent = { GlyphBadge(R.drawable.ic_sl_screen) },
        supportingContent = { ScaleField(size, Navbar.SIZES, Navbar.SIZE_STEP) { size = it } },
        colors = ListItemDefaults.onCard(),
    ) { Text("Size") }
}

/** Lets stepping or typing settle before it applies. */
const val SCALE_SETTLE_MS = 400L

private fun multiplier(percent: Int) = (percent / 100f).toString()

/** A percent [value] shown as a multiplier, stepped by [step] or typed. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ScaleField(value: Int, range: IntRange, step: Int, onChange: (Int) -> Unit) {
    var typed by remember { mutableStateOf(multiplier(value)) }
    fun step(by: Int) {
        // Onto the grid first, so a typed 1.3 steps to 1.25 or 1.5.
        val snapped = if (by > 0) (value / step + 1) * step else (value + step - 1) / step * step - step
        val next = snapped.coerceIn(range.first, range.last)
        typed = multiplier(next)
        onChange(next)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton({ step(-1) }, enabled = value > range.first) {
            Icon(painterResource(R.drawable.ic_sl_remove), "Smaller")
        }
        OutlinedTextField(
            typed,
            { text ->
                typed = text.filter { it.isDigit() || it == '.' }.take(4)
                typed.toFloatOrNull()?.let { (it * 100).roundToInt() }?.takeIf { it in range }?.let(onChange)
            },
            Modifier.width(96.dp).padding(horizontal = 8.dp),
            suffix = { Text("×") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        FilledTonalIconButton({ step(1) }, enabled = value < range.last) {
            Icon(painterResource(R.drawable.ic_sl_add), "Larger")
        }
    }
}

/** Defaults to 100. [shown] overrides the displayed value. */
@Composable
private fun PercentRow(icon: Int, title: String, dialogTitle: String, key: String, options: List<Int>, shown: String?, onPicked: () -> Unit) {
    val context = LocalContext.current
    val value = Variant.setting(context, key, "100").toIntOrNull() ?: 100
    var choosing by remember { mutableStateOf(false) }
    ListItem(
        onClick = { choosing = true },
        leadingContent = { GlyphBadge(icon) },
        supportingContent = { Text(shown ?: "$value%") },
        trailingContent = { Chevron() },
        colors = ListItemDefaults.onCard(),
    ) { Text(title) }
    if (choosing) {
        ChoiceDialog(dialogTitle, options.map { "$it%" }, if (shown != null) -1 else options.indexOf(value), { choosing = false }) {
            Variant.prefs(context).edit().putString(key, options[it].toString()).apply()
            choosing = false
            onPicked()
        }
    }
}
