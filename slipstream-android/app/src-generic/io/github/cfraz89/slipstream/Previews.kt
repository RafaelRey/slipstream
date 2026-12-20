package io.github.cfraz89.slipstream

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Bitmap
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.Rect
import androidx.compose.runtime.mutableIntStateOf
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.media.Image
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.lerp
import android.os.Handler
import android.os.HandlerThread
import java.util.concurrent.atomic.AtomicReference
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.github.cfraz89.slipstream.launcher.LauncherPreview
import io.github.cfraz89.slipstream.ui.R as UiR
import android.content.pm.PackageManager
import androidx.core.graphics.drawable.toBitmap
import io.github.cfraz89.slipstream.aa.AndroidAuto
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** The display preview's virtual display; one at a time. */
object PreviewDisplay {
    /** Opens and closes in order, so one preview's close can't take the next one's display. */
    val worker = Executors.newSingleThreadExecutor()

    /** The newest open, which owns the display. On [worker]. */
    private var latest: Any? = null

    class Open(val close: Runnable, val touch: Touch)

    /**
     * [context]'s profile into [out], at the scale of its head unit this size, or [scale]; null
     * without the service. On [worker].
     */
    fun open(context: Context, out: Surface, width: Int, height: Int, scale: Int? = null): Open? {
        val address = previewScreens(context, Profiles.currentId(context)).firstOrNull { it.size == width to height }?.address
        val layout = Navbar.layout(context, Rect(0, 0, width, height), address, scale)
        val d = layout.display
        val relay = Relay(out, width, height, d, emptyList(), 60)
        LauncherPreview.profile = Profiles.currentId(context)
        val density = ScreenStream.density(context, address, scale)
        val close = Variant.openPreview(context, d.width(), d.height(), density, relay.start())
        if (close == null) {
            relay.stop()
            LauncherPreview.profile = null
            return null
        }
        val bars = if (SlipstreamMode.isOn(context)) Variant.showBars(context, layout) else null
        val touch = Variant.touch(context, d.left, d.top, d.width(), d.height())
        val token = Any()
        latest = token
        return Open(Runnable {
            relay.stop()
            bars?.run()
            if (latest === token) {
                latest = null
                close.run()
                LauncherPreview.profile = null
            }
        }, touch)
    }
}

/** [base] editing [editingProfile]. */
class ProfileContext(base: Context, override val editingProfile: String) : ContextWrapper(base), ProfileEditor

/** A head unit screen to preview at. */
/** A head unit to preview at; [size] is null until it has streamed. */
data class PreviewScreen(val address: String, val title: String, val size: Pair<Int, Int>?)

/** [id]'s head units, first assigned first. The default profile's are those in no other. */
fun previewScreens(context: Context, id: String): List<PreviewScreen> {
    val known = Devices.all(context)
    val addresses = if (id == Profiles.default(context).id) {
        val assigned = Profiles.devices(context).map { it.address.uppercase() }.toSet()
        known.map { it.address }.filter { it.uppercase() !in assigned }
    } else {
        Profiles.devicesOf(context, id).map { it.address }
    }
    return addresses.mapNotNull { address ->
        known.firstOrNull { it.address.equals(address, ignoreCase = true) }
            ?.let { PreviewScreen(it.address, it.title, it.screen) }
    }
}

/** Of [screens] that have streamed, the connected head unit's, else the first. */
private fun defaultScreen(screens: List<PreviewScreen>, lastUnit: String? = null): PreviewScreen? {
    val streamed = screens.filter { it.size != null }
    val connected = Profiles.activeUnitAddress()?.takeIf { PhoneRemoteActivity.connected }
    return listOfNotNull(connected, lastUnit).firstNotNullOfOrNull { address ->
        streamed.firstOrNull { it.address.equals(address, ignoreCase = true) }
    } ?: streamed.firstOrNull()
}

/** [id]'s connected or last connected head unit's screen. */
fun headUnitScreen(context: Context, id: String): Pair<Int, Int>? =
    defaultScreen(previewScreens(context, id), Bluetooth.lastUnit(context))?.size

/** [id]'s connected or first head unit's screen, else the phone's. */
fun previewPanel(context: Context, id: String): Pair<Int, Int> =
    headUnitScreen(context, id) ?: panelSize(context)

/**
 * The display and phone previews side by side, each opening full screen on a tap, the display at
 * its panel. Outside [slipstream] the display is Android Auto's, with no still.
 */
@Composable
fun ProfilePreviews(
    context: Context,
    slipstream: Boolean,
    modifier: Modifier,
    showDisplay: Boolean = true,
    showPhone: Boolean = true,
    labels: Boolean = true,
    onDisplay: (Pair<Int, Int>?) -> Unit,
    onPhone: () -> Unit,
    collapse: PreviewsCollapse? = null,
    /** Buttons beside the previews. */
    displayAction: PreviewAction? = null,
    phoneAction: PreviewAction? = null,
) {
    val config = LocalConfiguration.current
    val phone = config.screenWidthDp.toFloat() / config.screenHeightDp
    val id = remember { Profiles.currentId(context) }
    val screens = remember { previewScreens(context, id) }
    var screen by remember { mutableStateOf(defaultScreen(screens, Bluetooth.lastUnit(context))) }
    val panel = screen?.size ?: remember { panelSize(context) }
    val panelAspect = panel.first / panel.second.toFloat()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val fraction = collapse?.fraction ?: 0f
        val carded = labels || displayAction != null || phoneAction != null
        val inner = if (carded) maxWidth - CARD_PADDING * 2 else maxWidth
        // Its short side at most half the phone's.
        val shortest = minOf(config.screenWidthDp, config.screenHeightDp).dp / 2 / minOf(1f, panelAspect)
        val displayFull = minOf(inner / panelAspect, shortest)
        val phoneFull = maxWidth * PHONE_SHARE / phone
        fun shrunk(full: Dp) = lerp(full, minOf(COLLAPSED, full), fraction)
        if (collapse != null) {
            val shrinks = listOfNotNull(
                (displayFull - minOf(COLLAPSED, displayFull)).takeIf { showDisplay },
                (phoneFull - minOf(COLLAPSED, phoneFull)).takeIf { showPhone },
            )
            val range = with(LocalDensity.current) { shrinks.fold(0.dp) { a, b -> a + b }.toPx() }
            SideEffect { collapse.range = range }
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (showDisplay) PreviewCard(if (labels) "Head unit" else null, displayAction) {
                // Connected, the session keeps it current.
                if (slipstream && !PhoneRemoteActivity.connected) RetakeOnChange(context, id, panel)
                Box(
                    Modifier.height(shrunk(displayFull)).aspectRatio(panelAspect)
                        .clip(SHAPE).background(Color.Black).clickable {
                            DisplayStills.cancel()
                            onDisplay(screen?.size)
                        },
                ) {
                    val still = DisplayStills.cached(context, id, panel)
                    if (still != null) {
                        Image(still.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else if (!slipstream) {
                        AndroidAutoTile(context, Modifier.align(Alignment.Center))
                    }
                    if (screens.isNotEmpty()) {
                        ScreenPicker(screens, screen, Modifier.align(Alignment.TopStart).padding(6.dp)) { screen = it }
                    }
                }
            }
            if (showPhone) PreviewCard(if (labels) "Phone" else null, phoneAction) {
                PhoneThumbnail(context, Modifier.height(shrunk(phoneFull)).aspectRatio(phone).clip(SHAPE), onPhone)
            }
        }
    }
}

/** [preview] centred, with [label] and [action] under it; in a card only when there are either. */
@Composable
private fun PreviewCard(label: String?, action: PreviewAction?, preview: @Composable () -> Unit) {
    if (label == null && action == null) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { preview() }
        return
    }
    SectionCard(MaterialTheme.colorScheme.surfaceContainer, padding = PaddingValues(CARD_PADDING)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { preview() }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label.orEmpty(), Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleMedium)
            action?.let { ActionButton(it) }
        }
    }
}

/** Of the width, for the phone preview. */
private const val PHONE_SHARE = 1 / 3f
private val CARD_PADDING = 16.dp

@Composable
private fun AndroidAutoTile(context: Context, modifier: Modifier) {
    val icon = remember {
        try {
            context.packageManager.getApplicationIcon(AndroidAuto.PACKAGE).toBitmap().asImageBitmap()
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        icon?.let { Image(it, null, Modifier.size(40.dp)) }
        Text("Android Auto", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, color = Color.White)
    }
}

class PreviewAction(val icon: Int, val label: String, val onClick: () -> Unit)

@Composable
private fun ActionButton(action: PreviewAction) {
    FilledTonalButton(action.onClick, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
        Icon(painterResource(action.icon), null, Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
        Text(action.label)
    }
}

/** Shrinks [ProfilePreviews] as the page scrolls down, before the page itself moves. */
class PreviewsCollapse {
    /** Pixels between full and collapsed. */
    var range by mutableFloatStateOf(0f)
    private var offset by mutableFloatStateOf(0f)
    val fraction get() = if (range <= 0f) 0f else (offset / range).coerceIn(0f, 1f)

    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (available.y >= 0f) return Offset.Zero
            val take = maxOf(available.y, offset - range)
            offset -= take
            return Offset(0f, take)
        }

        // Grows back only once the page is at its top.
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (available.y <= 0f) return Offset.Zero
            val take = minOf(available.y, offset)
            offset -= take
            return Offset(0f, take)
        }
    }
}

private val COLLAPSED = 128.dp

/** Which of [screens] the head unit preview shows. */
@Composable
private fun ScreenPicker(
    screens: List<PreviewScreen>,
    shown: PreviewScreen?,
    modifier: Modifier,
    onPick: (PreviewScreen) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.6f))
                .clickable { open = true }
                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                shown?.title ?: "Phone size",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(painterResource(UiR.drawable.ic_sl_expand), null, Modifier.size(18.dp), tint = Color.White)
        }
        DropdownMenu(open, { open = false }) {
            for (s in screens) {
                val size = s.size
                DropdownMenuItem(
                    text = { Text(s.title) },
                    onClick = {
                        open = false
                        onPick(s)
                    },
                    enabled = size != null,
                    leadingIcon = {
                        if (s.address == shown?.address) Icon(painterResource(UiR.drawable.ic_sl_check), null)
                    },
                    trailingIcon = {
                        Text(
                            size?.let { (w, h) -> "$w×$h" } ?: "Not connected yet",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }
        }
    }
}

/** Retakes [id]'s still when its settings change, and on resume, after changes made elsewhere. */
@Composable
private fun RetakeOnChange(context: Context, id: String, panel: Pair<Int, Int>) {
    var changes by remember { mutableIntStateOf(0) }
    DisposableEffect(id) {
        val prefs = Profiles.prefsOf(context, id)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> changes++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = state.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(id, panel, changes, resumed) {
        if (!resumed) return@LaunchedEffect
        // Lets a run of changes settle into one retake.
        delay(RETAKE_DELAY_MS)
        withContext(DisplayStills.dispatcher) { DisplayStills.take(context, id, panel) }
    }
}

private const val RETAKE_DELAY_MS = 300L

/** The phone remote at the phone's size, scaled down and inert. */
@Composable
private fun PhoneThumbnail(context: Context, modifier: Modifier, onTap: (() -> Unit)?) {
    val tones = remember { RemoteTones(context) }
    val scene by produceState<RemoteScene?>(null) { value = withContext(Dispatchers.IO) { RemoteScene.load(context, tones) } }
    val config = LocalConfiguration.current
    val title = remember { Profiles.activeUnitName(context) ?: "Connected" }
    Box(modifier.background(tones.surface)) {
        scene?.let { shown ->
            Box(Modifier.scaledFrom(config.screenWidthDp.dp, config.screenHeightDp.dp)) {
                RemoteControls(shown, Modifier.fillMaxSize()) { RemoteHeader(tones, title, it) }
            }
        }
        if (onTap != null) Box(Modifier.matchParentSize().clickable(onClick = onTap))
    }
}

/** The preview's panel: the phone's screen, upright. */
private fun panelSize(context: Context): Pair<Int, Int> {
    val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    return minOf(bounds.width(), bounds.height()) to maxOf(bounds.width(), bounds.height())
}

/**
 * [id]'s head unit, at [panel] or [previewPanel], and phone remote; at list-icon size unless sized to
 * fill [width].
 */
@Composable
fun ProfileMiniature(context: Context, id: String, width: Dp? = null, panel: Pair<Int, Int>? = null) {
    val profile = remember(id) { ProfileContext(context, id) }
    val config = LocalConfiguration.current
    val panel = panel ?: remember(id) { previewPanel(context, id) }
    val gap = if (width == null) 4.dp else WIDE_GAP
    val height = width?.let { miniatureHeight(config, it, panel) } ?: MINIATURE
    val shape = RoundedCornerShape(if (width == null) 6.dp else 8.dp)
    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
        if (SlipstreamMode.isOn(profile)) {
            val still = DisplayStills.cached(context, id, panel)
            LaunchedEffect(id, panel) {
                if (still == null && !PhoneRemoteActivity.connected) withContext(DisplayStills.dispatcher) { DisplayStills.take(profile, id, panel) }
            }
            Box(Modifier.height(height).aspectRatio(panel.first / panel.second.toFloat()).clip(shape).background(Color.Black)) {
                still?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
        PhoneThumbnail(
            profile,
            Modifier.height(height).aspectRatio(config.screenWidthDp.toFloat() / config.screenHeightDp).clip(shape),
            null,
        )
    }
}

private val MINIATURE = 56.dp
private val WIDE_GAP = 8.dp

/** Of a [ProfileMiniature] at [panel] filling [width]. */
fun miniatureHeight(config: Configuration, width: Dp, panel: Pair<Int, Int>): Dp =
    (width - WIDE_GAP) / (panel.first / panel.second.toFloat() + config.screenWidthDp.toFloat() / config.screenHeightDp)

/** Stills of each profile's head unit screen, taken one at a time. */
object DisplayStills {
    private const val TAG = "SlipstreamStills"
    /** In case the launcher never says it has drawn. */
    private const val DRAWN_TIMEOUT_MS = 5000L
    /** For the drawn frame to pass through the relay. */
    private const val RELAY_MS = 150L
    private const val SCALE = 2

    private val executor = Executors.newSingleThreadExecutor()
    val dispatcher = executor.asCoroutineDispatcher()
    private val taken = ConcurrentHashMap<String, Bitmap>()
    /** Bumped per still, so readers recompose. */
    private val versions = mutableStateMapOf<String, Int>()

    /** Per mode, which draw different screens. */
    private fun key(context: Context, id: String, panel: Pair<Int, Int>): String {
        val mode = if (SlipstreamMode.isOn(ProfileContext(context, id))) "" else AA_SUFFIX
        return "$id$mode@${panel.first}x${panel.second}"
    }

    private const val AA_SUFFIX = "-aa"

    /** External, so adb can read them. */
    private fun dir(context: Context) = File(context.externalCacheDir ?: context.cacheDir, "stills")

    private fun file(context: Context, key: String) = File(dir(context), "$key.webp")

    /** From memory, else disk. */
    fun cached(context: Context, id: String, panel: Pair<Int, Int>): Bitmap? {
        val key = key(context, id, panel)
        versions[key]
        return taken[key] ?: BitmapFactory.decodeFile(file(context, key).path)?.also { taken[key] = it }
    }

    /** At every panel. */
    fun forget(context: Context, id: String) {
        fun ours(name: String) = name.startsWith("$id@") || name.startsWith("$id$AA_SUFFIX@")
        taken.keys.removeAll(::ours)
        dir(context).listFiles()?.filter { ours(it.name) }?.forEach { it.delete() }
    }

    private fun keep(context: Context, id: String, panel: Pair<Int, Int>, still: Bitmap) {
        val key = key(context, id, panel)
        taken[key] = still
        versions[key] = (versions[key] ?: 0) + 1
        val f = file(context, key)
        try {
            f.parentFile?.mkdirs()
            f.outputStream().use { still.compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, it) }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't save the still of $id", e)
        }
    }

    /** The take in progress, counted down early by [cancel]. */
    @Volatile private var waiting: CountDownLatch? = null
    @Volatile private var cancelled = false
    private val frames = Handler(HandlerThread("SlipstreamStillFrames").apply { start() }.looper)

    /** Ends a take in progress without keeping it, freeing the display for a full preview. */
    fun cancel() {
        cancelled = true
        waiting?.countDown()
    }

    /** From the head unit's stream. Doesn't block. */
    fun live(context: Context, id: String, panel: Pair<Int, Int>, still: Bitmap) {
        executor.execute { keep(context, id, panel, still) }
    }

    /** From a full-size frame of a live preview. Doesn't block. */
    fun fromPreview(context: Context, id: String, panel: Pair<Int, Int>, frame: Bitmap) {
        executor.execute {
            keep(context, id, panel, Bitmap.createScaledBitmap(frame, panel.first / SCALE, panel.second / SCALE, true))
            frame.recycle()
        }
    }

    /** Null without the display server, or if the launcher never drew. Blocks. */
    fun take(context: Context, id: String, panel: Pair<Int, Int>): Bitmap? {
        cancelled = false
        Log.i(TAG, "Taking $id")
        // Open to close on the display's worker, so a full preview opens only after.
        val still = PreviewDisplay.worker.submit<Bitmap?> { capture(context, id, panel) }.get()
        still?.let { keep(context, id, panel, it) }
        return still
    }

    /** At [scale], not kept. Null without the display server. Blocks. */
    fun atScale(context: Context, id: String, panel: Pair<Int, Int>, scale: Int): Bitmap? {
        cancelled = false
        return PreviewDisplay.worker.submit<Bitmap?> { capture(context, id, panel, scale) }.get()
    }

    private fun capture(context: Context, id: String, panel: Pair<Int, Int>, scale: Int? = null): Bitmap? {
        // The launcher runs once; a session's display keeps it. Android Auto's come from its sessions and previews.
        if (cancelled || Session.current != null || !SlipstreamMode.isOn(ProfileContext(context, id))) return null
        val (width, height) = panel
        val reader = ImageReader.newInstance(
            width, height, PixelFormat.RGBA_8888, 3,
            HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        // Drained as frames land: a full reader stalls the relay, and its stop waits on it.
        val newest = AtomicReference<Image?>()
        reader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.let { newest.getAndSet(it)?.close() } }, frames)
        val drawn = CountDownLatch(1)
        waiting = drawn
        val onDrawn: (String) -> Unit = { if (it == id) drawn.countDown() }
        LauncherPreview.drawn += onDrawn
        Log.i(TAG, "Opening $id")
        val opened = PreviewDisplay.open(context, reader.surface, width, height, scale)
        if (opened == null) {
            LauncherPreview.drawn -= onDrawn
            waiting = null
            reader.close()
            return null
        }
        Log.i(TAG, "Opened $id")
        val wasDrawn = drawn.await(DRAWN_TIMEOUT_MS, TimeUnit.MILLISECONDS) && !cancelled
        Log.i(TAG, "Drawn $id: $wasDrawn")
        LauncherPreview.drawn -= onDrawn
        waiting = null
        if (wasDrawn) Thread.sleep(RELAY_MS) else Log.w(TAG, "No still of $id: not drawn")
        val still = if (!wasDrawn || cancelled) null else try {
            newest.getAndSet(null)?.use { image ->
                val plane = image.planes[0]
                val full = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, height, Bitmap.Config.ARGB_8888)
                full.copyPixelsFromBuffer(plane.buffer)
                // The relay leaves alpha unset.
                full.setHasAlpha(false)
                Bitmap.createScaledBitmap(Bitmap.createBitmap(full, 0, 0, width, height), width / SCALE, height / SCALE, true)
                    .also { full.recycle() }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "No still of $id", e)
            null
        }
        opened.close.run()
        reader.setOnImageAvailableListener(null, null)
        frames.post {
            newest.getAndSet(null)?.close()
            reader.close()
        }
        Log.i(TAG, "Closed $id: ${still != null}")
        return still
    }
}

/** Laid out at [width] by [height], drawn shrunk to fit. */
private fun Modifier.scaledFrom(width: Dp, height: Dp) = layout { measurable, constraints ->
    val w = width.roundToPx()
    val h = height.roundToPx()
    val placeable = measurable.measure(Constraints.fixed(w, h))
    val scale = minOf(constraints.maxWidth / w.toFloat(), constraints.maxHeight / h.toFloat())
    layout(constraints.maxWidth, constraints.maxHeight) {
        placeable.placeWithLayer(0, 0) {
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(0f, 0f)
        }
    }
}

private val SHAPE = RoundedCornerShape(12.dp)
