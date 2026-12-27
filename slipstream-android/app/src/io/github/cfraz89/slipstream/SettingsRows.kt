package io.github.cfraz89.slipstream

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import kotlin.math.roundToInt
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.ui.R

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
fun devicesSummary(context: Context, id: String): String {
    val known = Devices.all(context)
    return Profiles.devicesOf(context, id)
        .joinToString("\n") { d -> known.firstOrNull { it.address.equals(d.address, ignoreCase = true) }?.title ?: d.name }
        .ifEmpty { "No devices" }
}

/** Lets stepping or typing settle before it applies. */
const val SCALE_SETTLE_MS = 400L

fun scaleMultiplier(percent: Int) = (percent / 100f).toString().removeSuffix(".0")

/** A percent [value] shown as a multiplier, stepped by [step] or typed. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ScaleField(value: Int, range: IntRange, step: Int, onChange: (Int) -> Unit) {
    var typed by remember { mutableStateOf(scaleMultiplier(value)) }
    fun step(by: Int) {
        // Onto the grid first, so a typed 1.3 steps to 1.25 or 1.5.
        val snapped = if (by > 0) (value / step + 1) * step else (value + step - 1) / step * step - step
        val next = snapped.coerceIn(range.first, range.last)
        typed = scaleMultiplier(next)
        onChange(next)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton({ step(-1) }, enabled = value > range.first) {
            Icon(painterResource(R.drawable.ic_sl_remove), "Smaller")
        }
        OutlinedTextField(
            typed,
            { text ->
                typed = text.replace(',', '.').filter { it.isDigit() || it == '.' }.take(4)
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
