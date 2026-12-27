package io.github.cfraz89.slipstream

import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.indication
import androidx.compose.material3.ripple
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Icon
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import io.github.cfraz89.slipstream.ui.R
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
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import io.github.cfraz89.slipstream.launcher.HomeActivity
import io.github.cfraz89.slipstream.launcher.HomeBars
import io.github.cfraz89.slipstream.launcher.Prefs
import io.github.cfraz89.slipstream.launcher.ShortcutStore
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.thread

/** The navbar and status bar, drawn by the launcher in the strips freeform keeps apps out of. */
object BarWindow {
    /** So a quick tap shows. */
    // Of the navbar's content height.
    /** Along the bar, per button. */
    private const val BUTTON = 1.3f
    private const val GLYPH = 0.65f
    /** Behind a button whose panel is open. */
    private const val ON = 0xff3a3f4a
    /** A held app icon's size. */
    private const val PRESSED_SCALE = 0.85f
    /** Before the taskbar's pill, of the navbar's thickness. */
    private const val TASKBAR_GAP = 0.1f
    private const val STACKED_GAP = 0.25f
    /** After the status: less on a vertical bar, where it ends in a short line. */
    private const val STATUS_END = 0.5f
    private const val STACKED_STATUS_END = 0.2f
    /** Of the status bar's content height. */
    private const val SLIM_STATUS = 1.8f
    /** Outlines the app on top: the app icon's blue. */
    private const val ACTIVE = 0xff005faf
    private const val DIMMED = 0.4f
    private const val STATUS_REFRESH_MS = 10_000L
    /** Apps open and close without telling us. */
    private const val TASKBAR_REFRESH_MS = 1_000L
    private const val TAPPED_MS = 300L
    /** The bar shows this long from a touch on its grip. */
    private const val REVEAL_MS = 5_000L
    /** The grip's pill, of the bar's thickness. */
    private const val GRIP_LENGTH = 1.5f
    private const val GRIP_THICKNESS = 0.12f
    private const val GRIP_ALPHA = 0.6f
    /** How far inward of the grip a swipe may start, and how far it must travel. */
    private const val SWIPE_START_DP = 32
    private const val SWIPE_DP = 40
    /** Over home, blurred behind. */
    const val TINT = 0.6f
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var overlaysAllowed = false

    /** Blocks. [openApps] into home's panes, else their tiles show. */
    fun show(context: Context, layout: Navbar.Layout, openApps: Boolean = true): Runnable? {
        val view = layout.display
        val id = Shell.displayId
        if (id == null) {
            Shell.setBounds(null)
            return null
        }
        // Home's bars and headers sit over apps, and as system overlays, over them with the phone locked.
        if (!overlaysAllowed) {
            overlaysAllowed = Shell.setAppOp(APP_ID, "SYSTEM_ALERT_WINDOW", true) &&
                Shell.setAppOp(APP_ID, "SYSTEM_APPLICATION_OVERLAY", true)
        }
        val apps = Rect(layout.apps).apply { offset(-view.left, -view.top) }
        // Up to the navbar itself: the split's margin is the gap to it.
        val area = Rect(apps).apply {
            layout.bar?.rect?.let { Rect(it).apply { offset(-view.left, -view.top) } }?.let { b ->
                when {
                    b.right <= left -> left = b.right
                    b.left >= right -> right = b.left
                    b.bottom <= top -> top = b.bottom
                    else -> bottom = b.top
                }
            }
        }
        val split = HomeBars.split(area, (0 until Prefs.SIDES).map { Prefs.side(context, it) }, 0, Prefs.splitLayout(context))
            // Where a fullscreen app goes.
            .map { if (it.full) HomeBars.Side(it.index, Rect(apps), 0, it.value, full = true) else it }
        val full = split.any { it.full }
        val whole = Rect(0, 0, view.width(), view.height())
        val collapses = layout.bars.isNotEmpty()
        val grip = layout.bar?.takeIf { collapses }
            ?.let { Navbar.grip(context, it, view).apply { offset(-view.left, -view.top) } }
        val immersive = if (!collapses) null else Rect(whole).apply {
            grip?.let { g ->
                when {
                    g.height() == whole.height() && g.left == 0 -> left = g.right
                    g.height() == whole.height() -> right = g.left
                    g.top == 0 -> top = g.bottom
                    else -> bottom = g.top
                }
            }
        }
        val shown = Shown(context, view, full = full, grips = collapses)
        val insets = Rect(apps.left, apps.top, view.width() - apps.right, view.height() - apps.bottom)
        val panels = layout.bars.map {
            val rect = Rect(it.rect).apply { offset(-view.left, -view.top) }
            val status = it.kind == Navbar.Kind.STATUS
            HomeBars.Panel(
                rect, if (status) 0f else Navbar.corner(it.thickness),
                Color(Navbar.BACKGROUND).copy(alpha = TINT).toArgb(),
                Navbar.strip(context, it).apply { offset(-view.left, -view.top) }, shown.flat,
                // The status bar leaves no grip: it slides off the screen, and back with the navbar.
                grip = if (status && collapses) Rect(rect).apply { offset(0, -rect.height()) } else grip,
                collapsed = shown.collapsed,
            ) { collapsed -> shown.Panel(it, collapsed) }
        }
        val bars = HomeBars.Bars(
            id, insets, panels, split, shown.covered, { DeviceDisplay.goHome(context) },
            { Session.current?.splitChanged() }, view,
        )
        main.post { HomeBars.current = bars }
        HomeFocus.reset()
        val docked = split.filter { openApps && it.app != null }
        Shell.setBounds(
            apps, ComponentName(context, HomeActivity::class.java).flattenToString(),
            docked.map { it.rect }, docked.map { it.app!! }, immersive,
        )
        val swipe = if (!collapses) null else {
            val px = ScreenStream.density(context, DevicePrefs.current(context), null) / 160f
            val top = layout.status?.let { Rect(0, 0, whole.right, it.thickness) }
            EdgeSwipe(listOfNotNull(grip, top).map { GripSwipe(it, whole, px) }, shown)
        }
        edge = swipe
        return Runnable {
            if (edge === swipe) edge = null
            main.post {
                if (HomeBars.current === bars) HomeBars.current = null
                shown.close()
            }
        }
    }

    /** Any of [gestures] reveals [shown]. */
    private class EdgeSwipe(val gestures: List<GripSwipe>, val shown: Shown)

    /** A swipe that may reveal the bars, from where it began. */
    private class Swipe(val x: Float, val y: Float, val gestures: List<GripSwipe>)

    @Volatile private var edge: EdgeSwipe? = null
    /** On the touch thread. */
    private var swiping: Swipe? = null

    /** From a collapsed bar's [grip], with room inward for a gloved finger, in display pixels. */
    internal class GripSwipe(grip: Rect, view: Rect, px: Float) {
        private val distance = (SWIPE_DP * px).toInt()
        private val reach = (SWIPE_START_DP * px).toInt()
        private val vertical = grip.height() == view.height()
        private val inward = if (vertical) grip.left == view.left else grip.top == view.top
        private val zone = Rect(grip).apply {
            if (vertical) {
                if (inward) right += reach else left -= reach
            } else {
                if (inward) bottom += reach else top -= reach
            }
        }

        fun starts(x: Float, y: Float) = zone.contains(x.toInt(), y.toInt())
        fun reveals(dx: Float, dy: Float): Boolean {
            val travel = if (vertical) dx else dy
            return if (inward) travel >= distance else travel <= -distance
        }
    }

    /** A swipe in from a collapsed bar's edge reveals them all. */
    fun touched(action: Int, pointer: Int, x: Float, y: Float) {
        val edge = edge ?: return
        if (pointer != 0) return
        when (action) {
            Touch.DOWN -> swiping = Swipe(x, y, edge.gestures.filter { it.starts(x, y) }).takeIf { edge.shown.collapsed.value }
            Touch.MOVE -> swiping?.let { from ->
                if (from.gestures.any { it.reveals(x - from.x, y - from.y) }) {
                    swiping = null
                    main.post { edge.shown.reveal() }
                }
            }
            else -> swiping = null
        }
    }

    private class State(modules: BarModules) {
        var modules by mutableStateOf(modules)
        val parts get() = modules.shown()
        var status by mutableStateOf<Navbar.Status?>(null)
        /** As [Taskbar.arrange] gives them. */
        var apps by mutableStateOf(emptyList<String>())
        var active by mutableStateOf<String?>(null)
        /** Apps the taskbar has room for, as laid out. */
        var capacity = 0
        val covered = mutableStateOf(false)
        /** The top app hides the system bars. */
        var immersive by mutableStateOf(false)
    }

    internal class GripReveal(private val scope: CoroutineScope) {
        var visible by mutableStateOf(false)
            private set
        private var recollapse: kotlinx.coroutines.Job? = null

        fun reveal() {
            visible = true
            recollapse?.cancel()
            recollapse = scope.launch {
                delay(REVEAL_MS)
                visible = false
            }
        }
    }

    /**
     * The bars' contents. [settings] is read for the profile's choices; bars are placed relative to
     * [view]. [full] shows them as if under a fullscreen app. With [grips], they collapse under an
     * immersive app. A [preview] is inert, its taskbar showing the favourites.
     */
    class Shown(
        private val settings: Context,
        private val view: Rect,
        private val full: Boolean = false,
        private val grips: Boolean = false,
        private val preview: Boolean = false,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        private val state = State(Navbar.modules(settings))
        private val grip = GripReveal(scope)
        private val tapped = Channel<Unit>(Channel.CONFLATED)
        /** An app fills the apps' bounds over home. */
        val covered: androidx.compose.runtime.State<Boolean> get() = state.covered
        private val look = derivedStateOf {
            NavbarLook.of(
                state.covered.value, full, state.immersive, grips, grip.visible,
                !preview && HomeFocus.onNavbar(HomeBars.focus),
                !preview && (HomeBars.focus as? HomeBars.Focus.Pane)?.entered == true,
            )
        }
        val flat: androidx.compose.runtime.State<Boolean> = derivedStateOf { look.value.flat }
        val collapsed: androidx.compose.runtime.State<Boolean> = derivedStateOf { look.value.collapsed }

        init {
            scope.launch { refreshStatus() }
            if (!preview) scope.launch { refreshApps() }
        }

        /** [bar], placed on black. */
        @Composable
        fun Content(bar: Navbar.Bar) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.at(bar).background(Color(Navbar.BACKGROUND))) { Panel(bar, collapsed = false) }
            }
        }

        /** [bar] alone, filling its window, or its grip. */
        @Composable
        fun Panel(bar: Navbar.Bar, collapsed: Boolean) {
            val ripple = RippleConfiguration(Color(Navbar.FOREGROUND), RippleAlpha(0.3f, 0.2f, 0.15f, 0.3f))
            CompositionLocalProvider(LocalRippleConfiguration provides ripple) {
                if (collapsed && bar.kind == Navbar.Kind.NAVBAR) {
                    Grip(bar)
                } else {
                    val alpha by animateFloatAsState(if (look.value.dimmed) DIMMED else 1f, label = "dimmed")
                    val size = Modifier.requiredSize(bar.rect.width().toFloat().dp(), bar.rect.height().toFloat().dp())
                    Box(size.graphicsLayer { this.alpha = alpha }) { Modules(bar) }
                    if (bar.kind == Navbar.Kind.STATUS) ScreenCorners(size)
                }
            }
        }

        /** Black outside the screen's rounded top corners. */
        @Composable
        fun ScreenCorners(modifier: Modifier) {
            val radius = Navbar.screenCorner(settings).dp()
            Canvas(modifier.clipToBounds()) {
                val r = radius.toPx()
                val corners = Path().apply {
                    addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, r))
                    // Past the bar's end, so only its top is rounded.
                    addRoundRect(RoundRect(0f, 0f, size.width, size.height + 2 * r, CornerRadius(r)))
                    fillType = PathFillType.EvenOdd
                }
                clipRect(0f, 0f, size.width, minOf(r, size.height)) { drawPath(corners, Color.Black) }
            }
        }

        /** A pill across the strip, which shows the bars for [REVEAL_MS] when touched anywhere. */
        @Composable
        private fun Grip(bar: Navbar.Bar) {
            val modules = state.modules.shown(bar.kind)
            // Give the d-pad a target while the expanded buttons are out of composition.
            val focus = when {
                Navbar.Part.BUTTONS in modules -> homeButton()
                Navbar.Part.TASKBAR in modules -> state.apps.firstOrNull()?.let { HomeBars.Focus.Entry(it) }
                else -> null
            }
            Box(Modifier.fillMaxSize().target(bar, focus).clickable { reveal() }, contentAlignment = Alignment.Center) {
                val long = (bar.thickness * GRIP_LENGTH).dp()
                val thin = (bar.thickness * GRIP_THICKNESS).dp()
                Box(
                    (if (bar.vertical) Modifier.size(thin, long) else Modifier.size(long, thin))
                        .background(Color(Navbar.FOREGROUND).copy(alpha = GRIP_ALPHA), CircleShape),
                )
            }
        }

        fun reveal() = grip.reveal()

        @Composable
        private fun Modifier.at(bar: Navbar.Bar): Modifier {
            val r = bar.rect
            return offset((r.left - view.left).toFloat().dp(), (r.top - view.top).toFloat().dp())
                .size(r.width().toFloat().dp(), r.height().toFloat().dp())
                .clip(if (bar.kind == Navbar.Kind.STATUS) RectangleShape else RoundedCornerShape(Navbar.corner(bar.thickness).dp()))
        }

        fun close() = scope.cancel()

        private suspend fun refreshStatus() {
            while (true) {
                if (!preview) state.modules = Navbar.modules(settings)
                state.status = Navbar.status(settings)
                if (Navbar.Part.TEMPERATURE in state.parts) {
                    // May wait on the network.
                    withContext(Dispatchers.IO) { Navbar.refreshTemperature(settings) }
                    state.status = Navbar.status(settings)
                }
                delay(STATUS_REFRESH_MS)
            }
        }

        private suspend fun refreshApps() {
            while (true) {
                val (active, covered, immersive) = withContext(Dispatchers.IO) {
                    Triple(Shell.topPackage(), Shell.coversHome(), Shell.immersiveApps())
                }
                state.active = active
                state.covered.value = covered
                state.immersive = active in immersive
                if (Navbar.Part.TASKBAR in state.parts) {
                    val (recent, pinned) = withContext(Dispatchers.IO) { Shell.recentApps() to ShortcutStore.all(settings) }
                    state.apps = Taskbar.arrange(state.apps, pinned, recent, state.capacity)
                }
                withTimeoutOrNull(TASKBAR_REFRESH_MS) { tapped.receive() }
            }
        }

        private fun tap(action: () -> Unit) {
            if (preview) return
            thread(name = "slipstream-bar") { action() }
            // Use of a revealed bar keeps it up.
            if (grip.visible) reveal()
            // Shows the switch without waiting for the next poll.
            scope.launch {
                delay(TAPPED_MS)
                tapped.trySend(Unit)
            }
        }

        /** [bar]'s in order, the flexible ones sharing the room the rest leave. */
        @Composable
        fun Modules(bar: Navbar.Bar, modules: List<Navbar.Part> = state.modules.shown(bar.kind)) {
            val end = endInset(bar)
            val none = 0f.dp()
            val inset = { part: Navbar.Part? -> if (part != null && part.status) end else none }
            val items: @Composable (Modifier) -> Unit = { flex ->
                modules.forEachIndexed { i, part ->
                    Gap(bar, modules.getOrNull(i - 1), part)
                    Module(bar, part, if (part.flexible) flex else Modifier)
                }
            }
            if (bar.vertical) {
                Column(
                    Modifier.fillMaxSize().padding(top = inset(modules.firstOrNull()), bottom = inset(modules.lastOrNull())),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) { items(Modifier.weight(1f).fillMaxWidth()) }
            } else {
                Row(
                    Modifier.fillMaxSize().padding(start = inset(modules.firstOrNull()), end = inset(modules.lastOrNull())),
                    verticalAlignment = Alignment.CenterVertically,
                ) { items(Modifier.weight(1f).fillMaxHeight()) }
            }
        }

        /** Between [previous] and [part] when both are status modules. */
        @Composable
        private fun Gap(bar: Navbar.Bar, previous: Navbar.Part?, part: Navbar.Part) {
            if (previous?.status != true || !part.status) return
            val h = statusHeight(bar)
            Spacer(Modifier.size((h * if (bar.vertical) STACKED_GAP else 0.4f).dp()))
        }

        /** Between a status module and the bar's end. */
        @Composable
        private fun endInset(bar: Navbar.Bar): Dp =
            (statusHeight(bar) * if (bar.vertical) STACKED_STATUS_END else STATUS_END).dp()

        /** The content height status modules are drawn for: past the slim bar's, whose text would be tiny. */
        private fun statusHeight(bar: Navbar.Bar) =
            Navbar.contentHeight(bar.thickness, bar.padding) * if (bar.kind == Navbar.Kind.STATUS) SLIM_STATUS else 1f

        private fun homeButton() = if (state.covered.value) HomeBars.Focus.Home else HomeBars.Focus.Apps

        val temperature get() = state.status?.temperature

        /** One module as the bar draws it; a flexible one fills [modifier]. */
        @Composable
        fun Module(bar: Navbar.Bar, part: Navbar.Part, modifier: Modifier = Modifier) {
            val h = if (part.status) statusHeight(bar) else Navbar.contentHeight(bar.thickness, bar.padding).toFloat()
            val stacked = bar.vertical
            val iconHeight = (h * LocalBarScale.current).roundToInt()
            val status = state.status
            val text = TextStyle(color = Color(Navbar.FOREGROUND), fontSize = (h * if (stacked) 0.3f else 0.36f).sp())
            when (part) {
                Navbar.Part.BUTTONS -> {
                    val buttons: @Composable () -> Unit = {
                        Button(bar, h, R.drawable.ic_sl_nav_back, "Back", focus = HomeBars.Focus.Back) { DeviceDisplay.key(settings, Navbar.KEYCODE_BACK) }
                        // On home, its docked apps included, it opens the app drawer.
                        val focus = homeButton()
                        val home = focus == HomeBars.Focus.Apps
                        val drawer = home && HomeBars.drawerOpen
                        Button(
                            bar, h, if (home) R.drawable.ic_sl_apps else R.drawable.ic_sl_nav_home, if (home) "Apps" else "Home", drawer,
                            focus,
                        ) {
                            if (home) DeviceDisplay.allApps() else DeviceDisplay.goHome(settings)
                        }
                    }
                    if (stacked) Column(modifier) { buttons() } else Row(modifier.fillMaxHeight()) { buttons() }
                }
                Navbar.Part.TASKBAR -> TaskbarContent(bar, modifier)
                Navbar.Part.SPACER -> Spacer(modifier)
                Navbar.Part.SIGNAL -> Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                    status?.network?.takeIf { status.signal != null }?.let {
                        BasicText(it, style = text.copy(fontSize = (h * 0.28f).sp()))
                        Spacer(Modifier.width((h * 0.12f).dp()))
                    }
                    Canvas(Modifier.width(Navbar.signalWidth(h.toInt()).dp()).height((h * 0.4f).dp())) {
                        drawIntoCanvas {
                            Navbar.drawSignal(it.nativeCanvas, size.width, size.height / 2, iconHeight, status?.signal, Navbar.FOREGROUND)
                        }
                    }
                }
                Navbar.Part.BATTERY -> {
                    val icon: @Composable () -> Unit = {
                        Canvas(Modifier.width(Navbar.batteryWidth(h.toInt()).dp()).height((h * 0.36f).dp())) {
                            if (status != null) drawIntoCanvas {
                                Navbar.drawBattery(it.nativeCanvas, size.width, size.height / 2, iconHeight, status, Navbar.FOREGROUND)
                            }
                        }
                    }
                    val level = "${status?.battery ?: "-"}%"
                    if (stacked) {
                        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
                            icon()
                            Spacer(Modifier.height((h * 0.15f).dp()))
                            BasicText(level, style = text)
                        }
                    } else {
                        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                            icon()
                            Spacer(Modifier.width((h * 0.15f).dp()))
                            BasicText(level, style = text)
                        }
                    }
                }
                Navbar.Part.TEMPERATURE -> BasicText(status?.temperature ?: "-", modifier, style = text)
                Navbar.Part.CLOCK -> BasicText(clockTime(), modifier, style = text)
            }
        }

        /** Touched across the whole bar; ripples on a circle round its icon, which is filled while [on]. */
        @Composable
        private fun Button(
            bar: Navbar.Bar,
            h: Float,
            icon: Int,
            label: String,
            on: Boolean = false,
            focus: HomeBars.Focus? = null,
            action: () -> Unit,
        ) {
            val source = remember { MutableInteractionSource() }
            val length = (h * BUTTON).dp()
            Box(
                (if (bar.vertical) Modifier.fillMaxWidth().height(length) else Modifier.fillMaxHeight().width(length))
                    .target(bar, focus)
                    .clickable(source, null) { tap(action) },
                contentAlignment = Alignment.Center,
            ) {
                val fill by animateColorAsState(if (on) Color(ON) else Color.Transparent, label = "on")
                val ring = Modifier.focusIndicator(focus != null && focused(focus), focusColour(), CircleShape)
                Box(Modifier.size(h.dp()).then(ring).clip(CircleShape).background(fill).indication(source, ripple()), contentAlignment = Alignment.Center) {
                    Icon(painterResource(icon), label, Modifier.size((h * GLYPH).dp()), tint = Color(Navbar.FOREGROUND))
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

        /** As many apps as fit in [modifier]'s space, on a pill that sets them apart. */
        @Composable
        private fun TaskbarContent(bar: Navbar.Bar, modifier: Modifier) {
            val t = bar.thickness.toFloat()
            val across = t - 2 * bar.padding
            val pitch = t * Taskbar.PITCH
            BoxWithConstraints(modifier, contentAlignment = if (bar.vertical) Alignment.TopCenter else Alignment.CenterStart) {
                val gap = t * TASKBAR_GAP
                val scale = LocalBarScale.current
                val room = with(LocalDensity.current) { (if (bar.vertical) maxHeight else maxWidth).toPx() } / scale - gap
                val capacity = maxOf(0, (room / pitch).toInt())
                LaunchedEffect(capacity) {
                    state.capacity = capacity
                    tapped.trySend(Unit)
                }
                val apps = if (preview) {
                    remember(capacity) { Taskbar.arrange(emptyList(), ShortcutStore.all(settings), emptyList(), capacity) }
                } else {
                    state.apps
                }
                if (apps.isEmpty()) return@BoxWithConstraints
                val pill = (if (bar.vertical) Modifier.padding(top = gap.dp()) else Modifier.padding(start = gap.dp()))
                    .background(Color(Taskbar.PILL), RoundedCornerShape(50))
                val cells: @Composable () -> Unit = {
                    for (entry in apps) {
                        val focus = HomeBars.Focus.Entry(entry)
                        Cell(bar, pitch, across, Taskbar.appOf(entry) == state.active, focus, { DeviceDisplay.switchTo(settings, entry) }) { size ->
                            DrawableImage(Taskbar.icon(settings, entry), Modifier.size(size))
                        }
                    }
                }
                if (bar.vertical) Column(pill) { cells() } else Row(pill) { cells() }
            }
        }

        private fun focused(focus: HomeBars.Focus) = !preview && HomeBars.focus == focus

        @Composable
        private fun focusColour() = colorResource(android.R.color.system_accent1_200)

        /** Tells [HomeFocus] where home's [focus] is drawn, relative to home. */
        @Composable
        private fun Modifier.target(bar: Navbar.Bar, focus: HomeBars.Focus?): Modifier {
            if (focus == null || preview) return this
            DisposableEffect(focus) { onDispose { HomeFocus.navbar.remove(focus) } }
            return onGloballyPositioned {
                val b = it.boundsInRoot()
                HomeFocus.navbar[focus] = Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
                    .apply { offset(bar.rect.left - view.left, bar.rect.top - view.top) }
            }
        }

        /** [pitch] along the bar, [across] it; [content] is given its icon size. */
        @Composable
        private fun Cell(
            bar: Navbar.Bar,
            pitch: Float,
            across: Float,
            active: Boolean,
            focus: HomeBars.Focus,
            action: () -> Unit,
            content: @Composable (Dp) -> Unit,
        ) {
            val t = bar.thickness.toFloat()
            val icon = across * Taskbar.ICON
            val source = remember { MutableInteractionSource() }
            val ring = Modifier.size((minOf(across, icon + t * 0.16f)).dp())
            Box(
                (if (bar.vertical) Modifier.size(across.dp(), pitch.dp()) else Modifier.size(pitch.dp(), across.dp()))
                    .target(bar, focus)
                    .clickable(source, null) { tap(action) },
                contentAlignment = Alignment.Center,
            ) {
                if (active) Box(ring.border((t * 0.04f).dp(), Color(ACTIVE), CircleShape))
                Box(ring.focusIndicator(focused(focus), focusColour(), CircleShape))
                val pressed by source.collectIsPressedAsState()
                val scale by animateFloatAsState(if (pressed) PRESSED_SCALE else 1f, label = "press")
                Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) { content(icon.dp()) }
                // Above the opaque icon.
                Box(ring.clip(CircleShape).indication(source, ripple()))
            }
        }
    }
}

/** Panel pixels to the bar's drawn size, for one drawn off the device. */
val LocalBarScale = compositionLocalOf { 1f }

@Composable
private fun Float.dp(): Dp = with(LocalDensity.current) { (this@dp * LocalBarScale.current).toDp() }

@Composable
private fun Float.sp(): TextUnit = with(LocalDensity.current) { (this@sp * LocalBarScale.current).toSp() }

