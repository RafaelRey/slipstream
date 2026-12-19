package io.github.cfraz89.slipstream

import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import io.github.cfraz89.slipstream.launcher.HomeActivity
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.Prefs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.thread

/** The navbar, drawn by the launcher in the strip freeform keeps apps out of. */
object BarWindow {
    /** So a quick tap shows. */
    private const val LIT_MS = 150L
    /** Outlines the app on top: the app icon's blue. */
    private const val ACTIVE = 0xff005faf
    private const val STATUS_REFRESH_MS = 10_000L
    /** Apps open and close without telling us. */
    private const val TASKBAR_REFRESH_MS = 1_000L
    private const val TAPPED_MS = 300L
    /** Over home, blurred behind. */
    const val TINT = 0.3f
    /** Over each side, holding its button: room for a gloved finger. */
    private const val SIDE_HEADER_DP = 44
    private val main = Handler(Looper.getMainLooper())

    /** Blocks. */
    fun show(context: Context, layout: Navbar.Layout): Runnable? {
        val view = layout.display
        val id = Shell.displayId
        val dashboard = Variant.opensLauncher(context)
        if (id == null || (layout.bar == null && !dashboard)) {
            Shell.setBounds(null)
            return null
        }
        val apps = Rect(layout.apps).apply { offset(-view.left, -view.top) }
        val split = if (dashboard) split(context, apps, (0 until Prefs.SIDES).map { Prefs.side(context, it) }) else emptyList()
        val tiles = split.mapNotNull { it.value?.takeUnless(Prefs::isPanel) }
        val shown = Shown(context, view, layout.bar, layout.taskbar, tiles = tiles)
        val insets = Rect(apps.left, apps.top, view.width() - apps.right, view.height() - apps.bottom)
        val panels = listOfNotNull(
            layout.bar?.let {
                HomeBars.Panel(
                    Rect(it.rect).apply { offset(-view.left, -view.top) }, Navbar.corner(it.thickness),
                    Color(Navbar.BACKGROUND).copy(alpha = TINT).toArgb(),
                    Navbar.strip(context, it).apply { offset(-view.left, -view.top) }, shown.covered,
                ) { shown.NavbarPanel() }
            },
        )
        fun dock(picking: Int?) {
            val docked = split.filter { it.value != null && !Prefs.isPanel(it.value) && it.index != picking }
            Shell.setBounds(
                apps, ComponentName(context, HomeActivity::class.java).flattenToString(),
                docked.map { Rect(it.rect).apply { top += it.header } }, docked.map { it.value!! },
            )
        }
        val bars = HomeBars.Bars(id, insets, panels, split, { Variant.goHome(context) }, ::dock) { Session.current?.splitChanged() }
        main.post { HomeBars.current = bars }
        dock(null)
        return Runnable {
            main.post {
                if (HomeBars.current === bars) HomeBars.current = null
                shown.close()
            }
        }
    }

    private fun split(context: Context, apps: Rect, values: List<String?>): List<HomeBars.Side> {
        val header = (SIDE_HEADER_DP * ScreenStream.density(context, UnitSettings.current(context), null) / 160f).roundToInt()
        return HomeBars.split(apps, values, header, Prefs.splitLayout(context))
    }

    private class State {
        var parts by mutableStateOf(emptySet<Navbar.Part>())
        var status by mutableStateOf<Navbar.Status?>(null)
        /** As [Taskbar.arrange] gives them. */
        var apps by mutableStateOf(emptyList<String>())
        var active by mutableStateOf<String?>(null)
        val covered = mutableStateOf(false)
    }

    /**
     * [settings] is read for the profile's choices; the bar is placed relative to [view], tinted with
     * [tint]'s alpha. Taskbar starts with [tiles], the dashboard's packages.
     */
    class Shown(
        private val settings: Context,
        private val view: Rect,
        private val bar: Navbar.Bar?,
        private val taskbar: Navbar.Bar?,
        private val tint: Float = TINT,
        private val tiles: List<String> = emptyList(),
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private val state = State()
        private val tapped = Channel<Unit>(Channel.CONFLATED)
        /** An app fills the apps' bounds over home. */
        val covered: androidx.compose.runtime.State<Boolean> get() = state.covered

        init {
            state.parts = Navbar.parts(settings)
            if (bar != null) {
                scope.launch { refreshStatus() }
                scope.launch { refreshApps(taskbar) }
            }
        }

        /** The navbar, placed and tinted. */
        @Composable
        fun Content() {
            Box(Modifier.fillMaxSize()) {
                bar?.let { b ->
                    Box(Modifier.at(b).background(Color(Navbar.BACKGROUND).copy(alpha = tint))) { NavbarPanel() }
                }
            }
        }

        /** The navbar alone, filling its window. */
        @Composable
        fun NavbarPanel() {
            bar?.let { NavbarContent(it, taskbar) }
        }

        @Composable
        private fun Modifier.at(bar: Navbar.Bar): Modifier {
            val r = bar.rect
            return offset((r.left - view.left).toFloat().dp(), (r.top - view.top).toFloat().dp())
                .size(r.width().toFloat().dp(), r.height().toFloat().dp())
                .clip(RoundedCornerShape(Navbar.corner(bar.thickness).dp()))
        }

        /** [length] along [bar] from [from], across all of it. */
        @Composable
        private fun Modifier.along(bar: Navbar.Bar, from: Float, length: Float): Modifier =
            if (bar.vertical) offset(y = from.dp()).height(length.dp()).fillMaxWidth() else offset(x = from.dp()).width(length.dp()).fillMaxHeight()

        fun close() = scope.cancel()

        private suspend fun refreshStatus() {
            while (true) {
                state.parts = Navbar.parts(settings)
                state.status = Navbar.status(settings)
                if (Navbar.Part.TEMPERATURE in state.parts) {
                    // May wait on the network.
                    withContext(Dispatchers.IO) { Navbar.refreshTemperature(settings) }
                    state.status = Navbar.status(settings)
                }
                delay(STATUS_REFRESH_MS)
            }
        }

        private suspend fun refreshApps(taskbar: Navbar.Bar?) {
            while (true) {
                val (active, covered) = withContext(Dispatchers.IO) { Variant.topPackage() to Shell.coversHome() }
                state.active = active
                state.covered.value = covered
                if (taskbar != null) {
                    val (recent, pinned) = withContext(Dispatchers.IO) {
                        val pm = settings.packageManager
                        val tiled = tiles.mapNotNull { pm.getLaunchIntentForPackage(it)?.component }
                        val shortcuts = Variant.pinnedApps(settings).filter { s -> tiled.none { it.packageName == s.packageName } }
                        Variant.recentApps() to tiled + shortcuts
                    }
                    state.apps = Taskbar.arrange(state.apps, pinned, recent, Taskbar.capacity(taskbar))
                }
                withTimeoutOrNull(TASKBAR_REFRESH_MS) { tapped.receive() }
            }
        }

        private fun tap(action: () -> Unit) {
            thread(name = "slipstream-bar") { action() }
            // Shows the switch without waiting for the next poll.
            scope.launch {
                delay(TAPPED_MS)
                tapped.trySend(Unit)
            }
        }

        @Composable
        private fun NavbarContent(bar: Navbar.Bar, taskbar: Navbar.Bar?) {
            val h = Navbar.contentHeight(bar.thickness, bar.padding).toFloat()
            val parts = state.parts
            Box(Modifier.fillMaxSize()) {
                if (Navbar.Part.BUTTONS in parts) {
                    Button(bar, 0f, h * Navbar.BUTTONS_SPLIT, h * Navbar.BACK_X, h, { Variant.key(settings, Navbar.KEYCODE_BACK) }) { c ->
                        val g = h * 0.35f
                        drawPath(
                            Path().apply {
                                moveTo(c.x - g * 0.6f, c.y)
                                lineTo(c.x + g * 0.5f, c.y - g * 0.6f)
                                lineTo(c.x + g * 0.5f, c.y + g * 0.6f)
                                close()
                            },
                            Color(Navbar.FOREGROUND),
                        )
                    }
                    // On home, its docked apps included, it opens the app drawer.
                    val home = !state.covered.value
                    Button(
                        bar, h * Navbar.BUTTONS_SPLIT, h * Navbar.BUTTONS_END, h * Navbar.HOME_X, h,
                        { if (home) Variant.allApps() else Variant.goHome(settings) },
                    ) { c ->
                        if (home) drawDots(c, h * 0.75f) else drawCircle(Color(Navbar.FOREGROUND), h * 0.35f * 0.6f, c, style = Stroke(h * 0.06f))
                    }
                }
                taskbar?.let { t ->
                    val from = if (bar.vertical) t.rect.top - bar.rect.top else t.rect.left - bar.rect.left
                    TaskbarContent(t, Modifier.along(bar, from.toFloat(), t.length.toFloat()))
                }
                val end = (h * 0.5f).dp()
                if (bar.vertical) {
                    Status(h, parts, true, Modifier.align(Alignment.BottomCenter).padding(bottom = end))
                } else {
                    Status(h, parts, false, Modifier.align(Alignment.CenterEnd).padding(end = end))
                }
            }
        }

        /** Spans [from] to [to] along [bar]; its glyph and highlight centre on [centre]. */
        @Composable
        private fun Button(
            bar: Navbar.Bar,
            from: Float,
            to: Float,
            centre: Float,
            h: Float,
            action: () -> Unit,
            glyph: androidx.compose.ui.graphics.drawscope.DrawScope.(Offset) -> Unit,
        ) {
            val source = remember { MutableInteractionSource() }
            val lit = lit(source)
            Box(Modifier.along(bar, from, to - from).clickable(source, null) { tap(action) }) {
                Canvas(Modifier.fillMaxSize()) {
                    val c = if (bar.vertical) Offset(size.width / 2, centre - from) else Offset(centre - from, size.height / 2)
                    // The whole button, out to the bar's edge.
                    if (lit) drawRoundRect(Color(0xff3a3f4a), cornerRadius = androidx.compose.ui.geometry.CornerRadius(Navbar.corner(bar.thickness)))
                    glyph(c)
                }
            }
        }

        /** In a row, or with [stacked] one above another, battery icon over its level. */
        @Composable
        private fun Status(h: Float, parts: Set<Navbar.Part>, stacked: Boolean, modifier: Modifier) {
            val status = state.status ?: return
            val text = TextStyle(color = Color(Navbar.FOREGROUND), fontSize = (h * if (stacked) 0.3f else 0.36f).sp())
            val small = text.copy(fontSize = (h * 0.28f).sp())
            val gap = (h * if (stacked) Navbar.STACKED_GAP else 0.4f).dp()
            val signal: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    status.network?.takeIf { status.signal != null }?.let {
                        BasicText(it, style = small)
                        Spacer(Modifier.width((h * 0.12f).dp()))
                    }
                    Canvas(Modifier.width(Navbar.signalWidth(h.toInt()).dp()).height((h * 0.4f).dp())) {
                        drawIntoCanvas {
                            Navbar.drawSignal(it.nativeCanvas, size.width, size.height / 2, h.toInt(), status.signal, Navbar.FOREGROUND)
                        }
                    }
                }
            }
            val battery: @Composable () -> Unit = {
                Canvas(Modifier.width(Navbar.batteryWidth(h.toInt()).dp()).height((h * 0.36f).dp())) {
                    drawIntoCanvas {
                        Navbar.drawBattery(it.nativeCanvas, size.width, size.height / 2, h.toInt(), status, Navbar.FOREGROUND)
                    }
                }
            }
            val showsBattery = Navbar.Part.BATTERY in parts && status.battery != null
            val clock: @Composable () -> Unit = { BasicText(clockTime(), style = text) }
            if (stacked) {
                Column(modifier, verticalArrangement = Arrangement.spacedBy(gap), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (Navbar.Part.SIGNAL in parts) signal()
                    if (showsBattery) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            battery()
                            Spacer(Modifier.height((h * 0.15f).dp()))
                            BasicText("${status.battery}%", style = text)
                        }
                    }
                    if (Navbar.Part.TEMPERATURE in parts) BasicText(status.temperature ?: "-", style = text)
                    if (Navbar.Part.CLOCK in parts) clock()
                }
            } else {
                Row(modifier, horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                    if (Navbar.Part.SIGNAL in parts) signal()
                    if (showsBattery) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            battery()
                            Spacer(Modifier.width((h * 0.15f).dp()))
                            BasicText("${status.battery}%", style = text)
                        }
                    }
                    if (Navbar.Part.TEMPERATURE in parts) BasicText(status.temperature ?: "-", style = text)
                    if (Navbar.Part.CLOCK in parts) clock()
                }
            }
        }

        /** Hours and minutes, without AM/PM, ticking on the minute. */
        @Composable
        private fun clockTime(): String {
            val pattern = if (android.text.format.DateFormat.is24HourFormat(settings)) "H:mm" else "h:mm"
            val time by androidx.compose.runtime.produceState(android.text.format.DateFormat.format(pattern, System.currentTimeMillis()).toString(), pattern) {
                while (true) {
                    val now = System.currentTimeMillis()
                    value = android.text.format.DateFormat.format(pattern, now).toString()
                    kotlinx.coroutines.delay(60_000 - now % 60_000)
                }
            }
            return time
        }

        @Composable
        private fun TaskbarContent(bar: Navbar.Bar, modifier: Modifier) {
            val t = bar.thickness.toFloat()
            val across = t - 2 * bar.padding
            val pitch = Taskbar.pitch(bar)
            val icon = across * Taskbar.ICON
            val apps = state.apps
            Box(modifier) {
                if (apps.isNotEmpty()) {
                    // Sets it apart from the rest of the navbar.
                    val from = Taskbar.start(bar, 0) + pitch * 0.05f
                    val to = Taskbar.start(bar, apps.size - 1) + pitch * 0.95f
                    val pad = bar.padding.toFloat().dp()
                    Box(
                        (if (bar.vertical) Modifier.offset(pad, from.dp()).size(across.dp(), (to - from).dp())
                        else Modifier.offset(from.dp(), pad).size((to - from).dp(), across.dp()))
                            .background(Color(Taskbar.PILL), RoundedCornerShape(50)),
                    )
                }
                apps.forEachIndexed { i, entry ->
                    Cell(bar, i, icon, Taskbar.appOf(entry) == state.active, { Variant.switchTo(settings, entry) }) {
                        DrawableImage(Taskbar.icon(settings, entry), Modifier.size(icon.dp()))
                    }
                }
            }
        }

        @Composable
        private fun Cell(bar: Navbar.Bar, cell: Int, icon: Float, active: Boolean, action: () -> Unit, content: @Composable () -> Unit) {
            val t = bar.thickness.toFloat()
            val along = Taskbar.start(bar, cell).dp()
            val length = Taskbar.pitch(bar).dp()
            val source = remember { MutableInteractionSource() }
            val lit = lit(source)
            val place = if (bar.vertical) Modifier.offset(y = along).size(t.dp(), length) else Modifier.offset(x = along).size(length, t.dp())
            Box(place.clickable(source, null) { tap(action) }, contentAlignment = Alignment.Center) {
                val half = minOf(t * 0.45f, icon * 0.5f + t * 0.08f)
                if (lit) Box(Modifier.size((half * 2).dp()).background(Color(0xc03a3f4a), CircleShape))
                if (active) Box(Modifier.size((half * 2).dp()).border((t * 0.04f).dp(), Color(ACTIVE), CircleShape))
                content()
            }
        }

        @Composable
        private fun lit(source: MutableInteractionSource): Boolean {
            var lit by remember { mutableStateOf(false) }
            LaunchedEffect(source) {
                var since = 0L
                var off: Job? = null
                source.interactions.collect {
                    when (it) {
                        is PressInteraction.Press -> {
                            off?.cancel()
                            since = SystemClock.uptimeMillis()
                            lit = true
                        }
                        is PressInteraction.Release, is PressInteraction.Cancel -> off = launch {
                            delay(LIT_MS - (SystemClock.uptimeMillis() - since))
                            lit = false
                        }
                    }
                }
            }
            return lit
        }
    }
}

@Composable
private fun Float.dp(): Dp = with(LocalDensity.current) { this@dp.toDp() }

@Composable
private fun Float.sp(): TextUnit = with(LocalDensity.current) { this@sp.toSp() }

/** The app drawer's glyph, [size] across. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDots(centre: Offset, size: Float) {
    val step = size * 0.25f
    for (row in -1..1) for (column in -1..1) {
        drawCircle(Color(Navbar.FOREGROUND), size * 0.075f, centre + Offset(column * step, row * step))
    }
}
