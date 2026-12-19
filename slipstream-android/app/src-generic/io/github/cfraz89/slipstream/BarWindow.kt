package io.github.cfraz89.slipstream

import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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

/** The system bar and taskbar, drawn by the launcher in the strips freeform keeps apps out of. */
object BarWindow {
    /** So a quick tap shows. */
    private const val LIT_MS = 150L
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
    fun show(context: Context, layout: SystemBar.Layout): Runnable? {
        val view = layout.display
        val id = Shell.displayId
        val dashboard = Variant.opensLauncher(context)
        if (id == null || (layout.bar == null && layout.taskbar == null && !dashboard)) {
            Shell.setBounds(null)
            return null
        }
        val apps = Rect(layout.apps).apply { offset(-view.left, -view.top) }
        val split = if (dashboard) split(context, apps, (0 until Prefs.SIDES).map { Prefs.side(context, it) }) else emptyList()
        val shown = Shown(context, view, layout.bar, layout.taskbar)
        val insets = Rect(apps.left, apps.top, view.width() - apps.right, view.height() - apps.bottom)
        fun panel(bar: SystemBar.Bar, background: Int, content: @Composable () -> Unit) = HomeBars.Panel(
            Rect(bar.rect).apply { offset(-view.left, -view.top) }, SystemBar.corner(bar.thickness),
            Color(background).copy(alpha = TINT).toArgb(), content,
        )
        val panels = listOfNotNull(
            layout.bar?.let { panel(it, SystemBar.BACKGROUND) { shown.SystemBarPanel() } },
            layout.taskbar?.takeUnless { it.embedded }?.let { panel(it, Taskbar.BACKGROUND) { shown.TaskbarPanel() } },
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
        return HomeBars.split(apps, values, header, Prefs.splitLayout(context), Prefs.expanded(context))
    }

    private class State {
        var parts by mutableStateOf(emptySet<SystemBar.Part>())
        var status by mutableStateOf<SystemBar.Status?>(null)
        /** As [Taskbar.arrange] gives them. */
        var apps by mutableStateOf(emptyList<String>())
        var active by mutableStateOf<String?>(null)
    }

    /** [settings] is read for the profile's choices; bars are placed relative to [view], tinted with [tint]'s alpha. */
    class Shown(
        private val settings: Context,
        private val view: Rect,
        private val bar: SystemBar.Bar?,
        private val taskbar: SystemBar.Bar?,
        private val tint: Float = TINT,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private val state = State()
        private val tapped = Channel<Unit>(Channel.CONFLATED)

        init {
            state.parts = SystemBar.parts(settings)
            if (bar != null) scope.launch { refreshStatus() }
            if (bar != null || taskbar != null) scope.launch { refreshApps(taskbar) }
        }

        /** Every bar, each placed and tinted. */
        @Composable
        fun Content() {
            Box(Modifier.fillMaxSize()) {
                bar?.let { b ->
                    Box(Modifier.at(b).background(Color(SystemBar.BACKGROUND).copy(alpha = tint))) { SystemBarPanel() }
                }
                taskbar?.takeUnless { it.embedded }?.let { t ->
                    TaskbarContent(t, Modifier.at(t).background(Color(Taskbar.BACKGROUND).copy(alpha = tint)))
                }
            }
        }

        /** The system bar alone, filling its window. */
        @Composable
        fun SystemBarPanel() {
            bar?.let { SystemBarContent(it, taskbar?.takeIf { t -> t.embedded }) }
        }

        /** A taskbar off the system bar, filling its window. */
        @Composable
        fun TaskbarPanel() {
            taskbar?.let { TaskbarContent(it, Modifier.fillMaxSize()) }
        }

        @Composable
        private fun Modifier.at(bar: SystemBar.Bar): Modifier {
            val r = bar.rect
            return offset((r.left - view.left).toFloat().dp(), (r.top - view.top).toFloat().dp())
                .size(r.width().toFloat().dp(), r.height().toFloat().dp())
                .clip(RoundedCornerShape(SystemBar.corner(bar.thickness).dp()))
        }

        fun close() = scope.cancel()

        private suspend fun refreshStatus() {
            while (true) {
                state.parts = SystemBar.parts(settings)
                state.status = SystemBar.status(settings)
                if (SystemBar.Part.TEMPERATURE in state.parts) {
                    // May wait on the network.
                    withContext(Dispatchers.IO) { SystemBar.refreshTemperature(settings) }
                    state.status = SystemBar.status(settings)
                }
                delay(STATUS_REFRESH_MS)
            }
        }

        private suspend fun refreshApps(taskbar: SystemBar.Bar?) {
            while (true) {
                state.active = withContext(Dispatchers.IO) { Variant.topPackage() }
                if (taskbar != null) {
                    val (recent, pinned) = withContext(Dispatchers.IO) { Variant.recentApps() to Variant.pinnedApps(settings) }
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
        private fun SystemBarContent(bar: SystemBar.Bar, embedded: SystemBar.Bar?) {
            val h = SystemBar.contentHeight(bar.thickness, bar.padding).toFloat()
            val parts = state.parts
            Box(Modifier.fillMaxSize()) {
                if (SystemBar.Part.BUTTONS in parts) {
                    Button(0f, h * SystemBar.BUTTONS_SPLIT, h * SystemBar.BACK_X, h, { Variant.key(settings, SystemBar.KEYCODE_BACK) }) { c ->
                        val g = h * 0.35f
                        drawPath(
                            Path().apply {
                                moveTo(c.x - g * 0.6f, c.y)
                                lineTo(c.x + g * 0.5f, c.y - g * 0.6f)
                                lineTo(c.x + g * 0.5f, c.y + g * 0.6f)
                                close()
                            },
                            Color(SystemBar.FOREGROUND),
                        )
                    }
                    // On home, it opens the app drawer.
                    val home = state.active == Variant.APP_ID
                    Button(
                        h * SystemBar.BUTTONS_SPLIT, h * SystemBar.BUTTONS_END, h * SystemBar.HOME_X, h,
                        { if (home) Variant.allApps() else Variant.goHome(settings) },
                    ) { c ->
                        if (home) drawDots(c, h * 0.75f) else drawCircle(Color(SystemBar.FOREGROUND), h * 0.35f * 0.6f, c, style = Stroke(h * 0.06f))
                    }
                }
                embedded?.let { e ->
                    TaskbarContent(e, Modifier.offset(x = (e.rect.left - bar.rect.left).toFloat().dp()).width(e.rect.width().toFloat().dp()).fillMaxHeight())
                }
                Status(h, parts, Modifier.align(Alignment.CenterEnd).padding(end = (h * 0.5f).dp()))
            }
        }

        /** Spans [from] to [to] along the bar; its glyph and highlight centre on [centre]. */
        @Composable
        private fun Button(from: Float, to: Float, centre: Float, h: Float, action: () -> Unit, glyph: androidx.compose.ui.graphics.drawscope.DrawScope.(Offset) -> Unit) {
            val source = remember { MutableInteractionSource() }
            val lit = lit(source)
            Box(
                Modifier.offset(x = from.dp()).width((to - from).dp()).fillMaxHeight()
                    .clickable(source, null) { tap(action) },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val c = Offset(centre - from, size.height / 2)
                    if (lit) {
                        val half = Offset(h * 0.9f, h * 0.38f)
                        drawRoundRect(
                            Color(0xff3a3f4a), c - half, androidx.compose.ui.geometry.Size(half.x * 2, half.y * 2),
                            androidx.compose.ui.geometry.CornerRadius(half.y),
                        )
                    }
                    glyph(c)
                }
            }
        }

        @Composable
        private fun Status(h: Float, parts: Set<SystemBar.Part>, modifier: Modifier) {
            val status = state.status ?: return
            val text = TextStyle(color = Color(SystemBar.FOREGROUND), fontSize = (h * 0.36f).sp())
            val small = text.copy(fontSize = (h * 0.28f).sp())
            Row(modifier, horizontalArrangement = Arrangement.spacedBy((h * 0.4f).dp()), verticalAlignment = Alignment.CenterVertically) {
                if (SystemBar.Part.SIGNAL in parts) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        status.network?.takeIf { status.signal != null }?.let {
                            BasicText(it, style = small)
                            Spacer(Modifier.width((h * 0.12f).dp()))
                        }
                        Canvas(Modifier.width(SystemBar.signalWidth(h.toInt()).dp()).fillMaxHeight()) {
                            drawIntoCanvas {
                                SystemBar.drawSignal(it.nativeCanvas, size.width, size.height / 2, h.toInt(), status.signal, SystemBar.FOREGROUND)
                            }
                        }
                    }
                }
                if (SystemBar.Part.BATTERY in parts && status.battery != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Canvas(Modifier.width(SystemBar.batteryWidth(h.toInt()).dp()).fillMaxHeight()) {
                            drawIntoCanvas {
                                SystemBar.drawBattery(it.nativeCanvas, size.width, size.height / 2, h.toInt(), status, SystemBar.FOREGROUND)
                            }
                        }
                        Spacer(Modifier.width((h * 0.15f).dp()))
                        BasicText("${status.battery}%", style = text)
                    }
                }
                if (SystemBar.Part.TEMPERATURE in parts) BasicText(status.temperature ?: "-", style = text)
            }
        }

        @Composable
        private fun TaskbarContent(bar: SystemBar.Bar, modifier: Modifier) {
            val t = bar.thickness.toFloat()
            val pitch = Taskbar.pitch(bar)
            val icon = if (bar.embedded) (t - 2 * bar.padding) * Taskbar.EMBEDDED_ICON else t * Taskbar.ICON
            val apps = state.apps
            Box(modifier) {
                if (bar.embedded && apps.isNotEmpty()) {
                    // Sets it apart from the system bar.
                    val from = Taskbar.start(bar, 0) + pitch * 0.05f
                    val to = Taskbar.start(bar, apps.size - 1) + pitch * 0.95f
                    Box(
                        Modifier.offset(from.dp(), bar.padding.toFloat().dp())
                            .size((to - from).dp(), (t - 2 * bar.padding).dp())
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
        private fun Cell(bar: SystemBar.Bar, cell: Int, icon: Float, active: Boolean, action: () -> Unit, content: @Composable () -> Unit) {
            val t = bar.thickness.toFloat()
            val along = Taskbar.start(bar, cell).dp()
            val length = Taskbar.pitch(bar).dp()
            val source = remember { MutableInteractionSource() }
            val lit = lit(source)
            val place = if (bar.vertical) Modifier.offset(y = along).size(t.dp(), length) else Modifier.offset(x = along).size(length, t.dp())
            Box(place.clickable(source, null) { tap(action) }, contentAlignment = Alignment.Center) {
                if (lit) {
                    val half = minOf(t * 0.45f, icon * 0.5f + t * 0.12f)
                    Box(Modifier.size((half * 2).dp()).background(Color(0xc03a3f4a), RoundedCornerShape((half * 0.45f).dp())))
                }
                content()
                if (active) {
                    // Towards the apps on a side bar, under the icon otherwise.
                    Canvas(Modifier.fillMaxSize()) {
                        val gap = icon / 2 + (t - icon) / 4
                        val dot = center + if (bar.vertical) Offset(gap, 0f) else Offset(0f, gap)
                        drawCircle(Color(SystemBar.FOREGROUND), icon * 0.06f, dot)
                    }
                }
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
        drawCircle(Color(SystemBar.FOREGROUND), size * 0.075f, centre + Offset(column * step, row * step))
    }
}
