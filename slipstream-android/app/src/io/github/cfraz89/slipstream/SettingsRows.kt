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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
private val BAR_SIZES = listOf(75, 100, 125, 150, 200)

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
fun BarSizeRow(onChange: () -> Unit) {
    PercentRow(R.drawable.ic_sl_screen, "Height", "System bar height", SystemBar.KEY_SIZE, BAR_SIZES, null) {
        Session.current?.systemBarChanged()
        onChange()
    }
}

@Composable
fun TaskbarEdgeRow(enabled: Boolean, onChange: () -> Unit) {
    val context = LocalContext.current
    val edge = Taskbar.edge(context)
    var choosing by remember { mutableStateOf(false) }
    ListItem(
        onClick = { choosing = true },
        enabled = enabled,
        leadingContent = { GlyphBadge(R.drawable.ic_sl_bar_edge, muted = !enabled) },
        supportingContent = { Text(edge.title) },
        trailingContent = { Chevron() },
        colors = ListItemDefaults.onCard(),
    ) { Text("Edge") }
    if (choosing) {
        val edges = Taskbar.Edge.entries
        ChoiceDialog("Taskbar edge", edges.map { it.title }, edges.indexOf(edge), { choosing = false }) {
            Taskbar.setEdge(context, edges[it])
            choosing = false
            Session.current?.systemBarChanged()
            onChange()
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
