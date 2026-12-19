@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.cfraz89.slipstream

import android.content.Context
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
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
import androidx.compose.ui.text.style.TextAlign
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Percent. */
private const val MIN = 25
private const val MAX = 300
private const val STEP = 25
/** Lets a drag or typing settle before a preview or reconnect. */
private const val SETTLE_MS = 400L
private const val AA_SETTLE_MS = 1_500L
private const val LIVE_INTERVAL_MS = 1_500L
private const val LIVE_TIMEOUT_MS = 2_000L
private const val LIVE_STILL_SCALE = 0.5f
private val PREVIEW_MAX_HEIGHT = 360.dp

private fun multiplier(percent: Int) = (percent / 100f).toString()

/** [device]'s scale, previewed at its screen size, and its video insets. */
@Composable
fun DeviceDisplay(context: Context, device: KnownDevice) {
    val address = device.address
    val profileId = (Profiles.profileOf(context, address) ?: Profiles.default(context)).id
    val profile = remember(profileId) { ProfileContext(context, profileId) }
    val live = PhoneRemoteActivity.connected && address.equals(Profiles.activeUnitAddress(), ignoreCase = true)
    var scale by remember(address) { mutableIntStateOf(ScreenStream.scale(context, address)) }
    var typed by remember(address) { mutableStateOf(multiplier(scale)) }
    var saved by remember(address) { mutableIntStateOf(scale) }

    LaunchedEffect(scale) {
        if (scale == saved) return@LaunchedEffect
        // Each applies by reconnecting Android Auto.
        delay(if (live && !SlipstreamMode.isOn(profile)) AA_SETTLE_MS else SETTLE_MS)
        UnitSettings.put(context, address, ScreenStream.KEY_SCALE, scale.toString())
        UnitSettings.put(context, address, ScreenStream.KEY_DENSITY, null)
        DisplayStills.forget(context, profileId)
        saved = scale
        if (live) Session.current?.layoutChanged()
    }

    ScalePreview(context, profile, profileId, device, scale, live)
    ListItem(
        leadingContent = { GlyphBadge(UiR.drawable.ic_sl_text_size) },
        supportingContent = {
            fun step(by: Int) {
                // Onto the grid first, so a typed 1.3 steps to 1.25 or 1.5.
                val snapped = if (by > 0) (scale / STEP + 1) * STEP else (scale + STEP - 1) / STEP * STEP - STEP
                scale = snapped.coerceIn(MIN, MAX)
                typed = multiplier(scale)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton({ step(-1) }, enabled = scale > MIN) {
                    Icon(painterResource(UiR.drawable.ic_sl_remove), "Smaller")
                }
                OutlinedTextField(
                    typed,
                    { text ->
                        typed = text.filter { it.isDigit() || it == '.' }.take(4)
                        typed.toFloatOrNull()?.let { (it * 100).roundToInt() }
                            ?.takeIf { it in MIN..MAX }?.let { scale = it }
                    },
                    Modifier.width(96.dp).padding(horizontal = 8.dp),
                    suffix = { Text("×") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                FilledTonalIconButton({ step(1) }, enabled = scale < MAX) {
                    Icon(painterResource(UiR.drawable.ic_sl_add), "Larger")
                }
            }
        },
        colors = ListItemDefaults.onCard(),
    ) { Text("Scale") }

    VideoInsetsRow(address) {}
}

/** Taken at [scale] off the head unit; from its stream while it's [live]. */
@Composable
private fun ScalePreview(context: Context, profile: Context, profileId: String, device: KnownDevice, scale: Int, live: Boolean) {
    val slipstream = SlipstreamMode.isOn(profile)
    val panel = device.screen
    val note = when {
        live && slipstream -> null
        live -> "Android Auto reconnects to apply"
        !slipstream -> "Android Auto applies it from the next connection"
        panel == null -> "Previews once ${device.title} has connected"
        PhoneRemoteActivity.connected -> "Previews once the session ends"
        else -> null
    }
    var still by remember { mutableStateOf<Bitmap?>(null) }
    var taking by remember { mutableStateOf(false) }
    if (live) {
        LaunchedEffect(Unit) {
            while (true) {
                streamStill()?.let { still = it }
                delay(LIVE_INTERVAL_MS)
            }
        }
    } else if (panel != null && note == null) {
        LaunchedEffect(scale) {
            delay(SETTLE_MS)
            taking = true
            withContext(DisplayStills.dispatcher) { DisplayStills.atScale(profile, profileId, panel, scale) }?.let { still = it }
            taking = false
        }
    }
    val shape = still?.takeIf { live }?.let { it.width to it.height } ?: panel
    if (shape != null && (live || note == null)) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .heightIn(max = PREVIEW_MAX_HEIGHT)
                    .aspectRatio(shape.first / shape.second.toFloat(), matchHeightConstraintsFirst = shape.second > shape.first)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                still?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                if (taking) LoadingIndicator(color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    note?.let {
        Text(
            it,
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** The head unit's screen as streamed; null if the stream doesn't answer. */
private suspend fun streamStill(): Bitmap? = withTimeoutOrNull(LIVE_TIMEOUT_MS) {
    suspendCancellableCoroutine { done ->
        val stream = ScreenStream.current
        if (stream == null) done.resume(null) else stream.captureScreen(LIVE_STILL_SCALE) { if (done.isActive) done.resume(it) }
    }
}
