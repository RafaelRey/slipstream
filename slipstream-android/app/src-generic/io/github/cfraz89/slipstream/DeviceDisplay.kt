@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.cfraz89.slipstream

import android.content.Context
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.cfraz89.slipstream.ui.R as UiR
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val SLIDER_MIN = 50
private const val SLIDER_MAX = 200
private const val SLIDER_STEP = 10
private const val TYPED_MIN = 25
private const val TYPED_MAX = 300
/** Lets a drag or typing settle before a preview or reconnect. */
private const val SETTLE_MS = 400L
private val PREVIEW_MAX_HEIGHT = 360.dp

/** [device]'s scale, previewed at its screen size, and its video insets. */
@Composable
fun DeviceDisplay(context: Context, device: KnownDevice) {
    val address = device.address
    val profileId = (Profiles.profileOf(context, address) ?: Profiles.default(context)).id
    val profile = remember(profileId) { ProfileContext(context, profileId) }
    val live = PhoneRemoteActivity.connected && address.equals(Profiles.activeUnitAddress(), ignoreCase = true)
    var scale by remember(address) { mutableIntStateOf(ScreenStream.scale(context, address)) }
    var typed by remember(address) { mutableStateOf(scale.toString()) }
    var saved by remember(address) { mutableIntStateOf(scale) }

    LaunchedEffect(scale) {
        if (scale == saved) return@LaunchedEffect
        delay(SETTLE_MS)
        UnitSettings.put(context, address, ScreenStream.KEY_SCALE, scale.toString())
        UnitSettings.put(context, address, ScreenStream.KEY_DENSITY, null)
        DisplayStills.forget(context, profileId)
        saved = scale
        if (live) Session.current?.layoutChanged()
    }

    ListItem(
        leadingContent = { GlyphBadge(UiR.drawable.ic_sl_text_size) },
        supportingContent = {
            Slider(
                value = scale.toFloat().coerceIn(SLIDER_MIN.toFloat(), SLIDER_MAX.toFloat()),
                onValueChange = {
                    scale = it.roundToInt()
                    typed = scale.toString()
                },
                valueRange = SLIDER_MIN.toFloat()..SLIDER_MAX.toFloat(),
                steps = (SLIDER_MAX - SLIDER_MIN) / SLIDER_STEP - 1,
            )
        },
        trailingContent = {
            OutlinedTextField(
                typed,
                { text ->
                    typed = text.filter(Char::isDigit).take(3)
                    typed.toIntOrNull()?.takeIf { it in TYPED_MIN..TYPED_MAX }?.let { scale = it }
                },
                Modifier.width(88.dp),
                suffix = { Text("%") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        colors = ListItemDefaults.onCard(),
    ) { Text("Scale") }

    ScalePreview(context, profile, profileId, device, scale, live)
    VideoInsetsRow(address) {}
}

/** Taken at [scale] off the head unit; the head unit itself while it's [live]. */
@Composable
private fun ScalePreview(context: Context, profile: Context, profileId: String, device: KnownDevice, scale: Int, live: Boolean) {
    val slipstream = SlipstreamMode.isOn(profile)
    val panel = device.screen
    val note = when {
        live && slipstream -> "Applies on ${device.title} as you change it"
        live -> "Android Auto reconnects to apply"
        !slipstream -> "Android Auto applies it from the next connection"
        panel == null -> "Previews once ${device.title} has connected"
        PhoneRemoteActivity.connected -> "Previews once the session ends"
        else -> null
    }
    if (note != null || panel == null) {
        Text(
            note.orEmpty(),
            Modifier.padding(start = 72.dp, end = 16.dp, bottom = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    var still by remember { mutableStateOf<Bitmap?>(null) }
    var taking by remember { mutableStateOf(false) }
    LaunchedEffect(scale) {
        delay(SETTLE_MS)
        taking = true
        withContext(DisplayStills.dispatcher) { DisplayStills.atScale(profile, profileId, panel, scale) }?.let { still = it }
        taking = false
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .heightIn(max = PREVIEW_MAX_HEIGHT)
                .aspectRatio(panel.first / panel.second.toFloat(), matchHeightConstraintsFirst = panel.second > panel.first)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            still?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            if (taking) LoadingIndicator(color = MaterialTheme.colorScheme.primary)
        }
    }
}
