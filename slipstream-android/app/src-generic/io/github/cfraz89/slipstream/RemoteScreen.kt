package io.github.cfraz89.slipstream

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.cfraz89.slipstream.launcher.AppEntry
import io.github.cfraz89.slipstream.launcher.AppRepository
import io.github.cfraz89.slipstream.launcher.Prefs
import io.github.cfraz89.slipstream.launcher.ShortcutStore
import io.github.cfraz89.slipstream.launcher.hudCaption
import io.github.cfraz89.slipstream.launcher.hudText
import io.github.cfraz89.slipstream.launcher.tappable
import io.github.cfraz89.slipstream.ui.R as UiR
import io.github.cfraz89.slipstream.launcher.R as LauncherR

/** The phone remote's colours, always dark (res/values-night). */
class RemoteTones(context: Context) {
    private val night = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply {
            uiMode = Configuration.UI_MODE_NIGHT_YES or (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv())
        },
    )
    private fun tone(id: Int) = Color(night.getColor(id))
    val surface = tone(R.color.sl_surface)
    val onSurface = tone(R.color.sl_on_surface)
    val onSurfaceVariant = tone(R.color.sl_on_surface_variant)
    val neutral = tone(R.color.sl_surface_container_highest)
    val primaryContainer = tone(R.color.sl_primary_container)
    val onPrimaryContainer = tone(R.color.sl_on_primary_container)
    val tertiary = tone(R.color.sl_tertiary)
    val tertiaryContainer = tone(R.color.sl_tertiary_container)
    val onTertiaryContainer = tone(R.color.sl_on_tertiary_container)
    val primary = tone(R.color.sl_primary)
    val sheet = tone(R.color.sl_surface_container_high)
}

/** What the remote's controls show, and what they do; the defaults leave them inert. */
class RemoteScene(
    val tones: RemoteTones,
    val rows: List<List<RemoteControl>>,
    val layout: RemoteLayout,
    val slots: List<AppEntry?>,
    val columns: Int,
    val showsApps: Boolean,
    val press: RemotePress? = null,
    val openApp: (AppEntry) -> Unit = {},
    val appMenu: (Int, AppEntry) -> Unit = { _, _ -> },
    val pickSlot: (Int) -> Unit = {},
    val allApps: () -> Unit = {},
) {
    companion object {
        /** [context]'s profile, inert. Slow: loads app icons. */
        fun load(context: Context, tones: RemoteTones): RemoteScene {
            val rows = RemoteControl.rows(context)
            val slots = (0 until Prefs.slotCount(context)).map { index ->
                ShortcutStore.get(context, index)?.let { AppRepository.entryFor(context, it) }
            }
            return RemoteScene(
                tones, rows, RemoteLayout.load(context), slots, Prefs.columns(context),
                rows.any { RemoteControl.APPS in it } && SlipstreamMode.isOn(context),
            )
        }
    }
}

/** The remote, with the launcher beside or above it when apps are shown. */
@Composable
fun RemoteControls(scene: RemoteScene, modifier: Modifier, header: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(modifier) {
        val body = Modifier.padding(start = SCREEN_PADDING, end = SCREEN_PADDING, bottom = SCREEN_PADDING)
        if (maxWidth > maxHeight) {
            Column(Modifier.fillMaxSize()) {
                header(Modifier.fillMaxWidth())
                // The launcher beside the other rows, which are too many to stack under it.
                Row(Modifier.weight(1f).fillMaxWidth().then(body), verticalAlignment = Alignment.CenterVertically) {
                    if (scene.showsApps) {
                        RemoteLauncher(scene, Modifier.weight(2f).fillMaxHeight())
                        Spacer(Modifier.width(MODULE_GAP))
                    }
                    RemoteRows(scene, Modifier.weight(1f).fillMaxHeight(), withApps = false)
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                header(Modifier.fillMaxWidth())
                RemoteRows(scene, Modifier.weight(1f).fillMaxWidth().then(body), withApps = scene.showsApps)
            }
        }
    }
}

/** The logo, [title], and head unit, edit profile and disconnect buttons; null taps leave them inert. */
@Composable
fun RemoteHeader(
    tones: RemoteTones,
    title: String,
    modifier: Modifier,
    logo: Modifier = Modifier,
    titled: Modifier = Modifier,
    onEditProfile: (() -> Unit)? = null,
    device: DeviceIcon = DeviceIcon.SCREEN,
    onDevice: (() -> Unit)? = null,
    onDisconnect: (() -> Unit)? = null,
) {
    HudAppBar(
        tones,
        modifier,
        title = {
            Text(
                title,
                style = hudText(20.sp, FontWeight.SemiBold, tones.onSurface),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = titled,
            )
        },
        // The bar insets navigation icons for a 48 dp button's padding, which the logo lacks.
        navigationIcon = {
            Box(Modifier.padding(start = 12.dp)) { Image(painterResource(R.drawable.ic_sl_app), null, logo.size(44.dp)) }
        },
    ) {
        HeaderButton(tones, device.res, "Head unit settings", onDevice)
        HeaderButton(tones, UiR.drawable.ic_sl_profiles, "Edit profile", onEditProfile)
        HeaderButton(tones, UiR.drawable.ic_sl_power, "Disconnect", onDisconnect)
    }
}

/** On the remote's own background, with insets left to the screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HudAppBar(
    tones: RemoteTones,
    modifier: Modifier,
    title: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = title,
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        windowInsets = WindowInsets(0),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            titleContentColor = tones.onSurface,
            actionIconContentColor = tones.onSurface,
            navigationIconContentColor = tones.onSurface,
        ),
    )
}

@Composable
fun HeaderButton(tones: RemoteTones, icon: Int, description: String, onTap: (() -> Unit)?) {
    Tooltipped(description) {
        Box(
            Modifier.size(48.dp).then(if (onTap == null) Modifier else Modifier.tappable(CircleShape, onClick = onTap)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), description, tint = tones.onSurface, modifier = Modifier.size(24.dp))
        }
    }
}

/** The rows set in settings, spare height split evenly between them; a row's tiles share its width. */
@Composable
private fun RemoteRows(scene: RemoteScene, modifier: Modifier, withApps: Boolean) {
    val shown = scene.rows.map { row -> row.filter { it != RemoteControl.APPS || withApps } }.filter { it.isNotEmpty() }
    // Shrinks to the height that's left: the launcher, or without it the d-pad.
    val flexes = if (shown.any { RemoteControl.APPS in it }) RemoteControl.APPS else RemoteControl.REMOTE
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = EvenGaps(MODULE_GAP)) {
        for (row in shown) {
            val flexible = flexes in row
            Row(
                (if (flexible) Modifier.weight(1f, fill = false) else Modifier).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MODULE_GAP),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (control in row) {
                    BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.Center) { Tile(scene, control, maxWidth) }
                }
            }
        }
    }
}

/** Scaled down to [width] where its full size doesn't fit. */
@Composable
private fun Tile(scene: RemoteScene, control: RemoteControl, width: Dp) {
    val tones = scene.tones
    when (control) {
        RemoteControl.APPS -> RemoteLauncher(scene, Modifier.fillMaxWidth())
        RemoteControl.NAV -> {
            val size = minOf(NAV_MAX, (width - 20.dp) / 2)
            Row(horizontalArrangement = Arrangement.spacedBy(size * 0.18f)) {
                KeyButton(scene, KeyEvent.KEYCODE_BACK, R.drawable.ic_sl_nav_back, "Back", size, tones.tertiaryContainer, tones.onTertiaryContainer)
                KeyButton(scene, KeyEvent.KEYCODE_HOME, R.drawable.ic_sl_nav_home, "Home", size, tones.tertiaryContainer, tones.onTertiaryContainer)
            }
        }
        RemoteControl.MEDIA -> {
            val scale = minOf(1f, width / MEDIA_WIDTH)
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp * scale), verticalAlignment = Alignment.CenterVertically) {
                KeyButton(scene, KeyEvent.KEYCODE_MEDIA_PREVIOUS, R.drawable.ic_sl_skip_previous, "Previous track", 64.dp * scale)
                KeyButton(
                    scene, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, R.drawable.ic_sl_play_pause, "Play or pause", 80.dp * scale,
                    tones.primaryContainer, tones.onPrimaryContainer,
                )
                KeyButton(scene, KeyEvent.KEYCODE_MEDIA_NEXT, R.drawable.ic_sl_skip_next, "Next track", 64.dp * scale)
            }
        }
        RemoteControl.REMOTE -> RemoteTile(scene, width)
    }
}

/** Filling [width], unless the height there is runs out first. */
@Composable
private fun RemoteTile(scene: RemoteScene, width: Dp) {
    val grid = scene.layout
    if (grid.rows == 0) return
    val tones = scene.tones
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val wide = width / grid.columns
        val cell = if (constraints.hasBoundedHeight) minOf(wide, maxHeight / grid.rows) else wide
        RemoteGrid(grid, cell, RemoteColours(tones.neutral, tones.onSurface, tones.primaryContainer, tones.onPrimaryContainer), scene.press)
    }
}

/** Held while the finger is down, so long presses work. */
@Composable
private fun KeyButton(
    scene: RemoteScene,
    code: Int,
    icon: Int,
    description: String,
    size: Dp,
    fill: Color = scene.tones.neutral,
    tint: Color = scene.tones.onSurface,
) {
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val press = scene.press
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(fill)
            .background(if (pressed) scene.tones.onSurface.copy(alpha = 0.16f) else Color.Transparent)
            .semantics {
                role = Role.Button
                contentDescription = description
                onClick {
                    press?.invoke(code, true)
                    press?.invoke(code, false)
                    true
                }
            }
            .pointerInput(code, press) {
                if (press == null) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown().consume()
                    pressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    press(code, true)
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        pressed = false
                        press(code, false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), null, tint = tint, modifier = Modifier.size(size * 0.44f))
    }
}

/** Mirrors the head unit launcher's grid and taskbar. */
@Composable
private fun RemoteLauncher(scene: RemoteScene, modifier: Modifier) {
    val tones = scene.tones
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val width = scene.columns.coerceAtLeast(1)
        val rows = scene.slots.chunked(width)
        val rowCount = rows.size.coerceAtLeast(1)
        val gridHeight = maxHeight - TASKBAR - TASKBAR_GAP - ROW_GAP * (rowCount - 1)
        val cellHeight = gridHeight / rowCount
        val icon = minOf(maxWidth / width * 0.6f, cellHeight - 40.dp, 72.dp).coerceAtLeast(28.dp)
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
                rows.forEachIndexed { r, row ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        row.forEachIndexed { c, entry ->
                            val index = r * width + c
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                if (entry == null) {
                                    Box(
                                        Modifier.size(icon).tappable(CircleShape) { scene.pickSlot(index) }.alpha(0.75f),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(painterResource(LauncherR.drawable.ic_add_slot), "Empty slot", Modifier.fillMaxSize(0.8f))
                                    }
                                } else {
                                    AppCell(
                                        tones, entry.icon, entry.label, icon, Modifier.fillMaxWidth(),
                                        onLongClick = { scene.appMenu(index, entry) },
                                    ) { scene.openApp(entry) }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(TASKBAR_GAP))
            Taskbar(scene)
        }
    }
}

@Composable
private fun Taskbar(scene: RemoteScene) {
    val view = LocalView.current
    Row(
        Modifier.height(TASKBAR).clip(CircleShape).background(scene.tones.neutral).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.fillMaxHeight().padding(vertical = 8.dp).tappable(CircleShape) {
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                scene.allApps()
            }.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_sl_apps), null, tint = scene.tones.onSurface, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(10.dp))
            Text("All apps", style = hudText(16.sp, FontWeight.SemiBold, scene.tones.onSurface))
        }
    }
}

@Composable
fun AppCell(
    tones: RemoteTones,
    icon: Drawable,
    label: String,
    size: Dp,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onTap: () -> Unit,
) {
    val view = LocalView.current
    Column(
        modifier
            .tappable(
                RoundedCornerShape(16.dp),
                onLongClick = onLongClick?.let { long ->
                    {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        long()
                    }
                },
            ) {
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onTap()
            }
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DrawableImage(icon, Modifier.size(size))
        Spacer(Modifier.height(6.dp))
        Text(
            label,
            style = hudCaption().copy(color = tones.onSurfaceVariant),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** Spare height split evenly around and between the items, the gaps between at least [min]. */
private class EvenGaps(private val min: Dp) : Arrangement.Vertical {
    override val spacing = min

    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        if (sizes.isEmpty()) return
        val spare = totalSize - sizes.sum()
        val between = sizes.size - 1
        val gap = maxOf(min.roundToPx(), spare / (between + 2))
        var y = maxOf(0, (spare - gap * between) / 2)
        sizes.forEachIndexed { i, size ->
            outPositions[i] = y
            y += size + gap
        }
    }
}

private val TASKBAR = 64.dp
private val ROW_GAP = 12.dp
private val TASKBAR_GAP = 24.dp
val MODULE_GAP = 32.dp

/** Around everything below the app bar. */
val SCREEN_PADDING = 24.dp
/** The media keys at full size: two 64 dp, one 80 dp, two 20 dp gaps. */
private val MEDIA_WIDTH = 248.dp
/** As big as the media keys' play button. */
private val NAV_MAX = 80.dp
